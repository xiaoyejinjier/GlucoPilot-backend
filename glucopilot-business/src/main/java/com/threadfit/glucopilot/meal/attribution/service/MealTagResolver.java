package com.threadfit.glucopilot.meal.attribution.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.threadfit.glucopilot.ai.business.meal.dto.MealAnalysisDtos;
import com.threadfit.glucopilot.ai.business.meal.service.MealFoodCatalogService;
import com.threadfit.glucopilot.meal.attribution.engine.MealTagAttribution;
import com.threadfit.glucopilot.meal.attribution.entity.FoodAlias;
import com.threadfit.glucopilot.meal.attribution.entity.FoodTagRel;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodAliasMapper;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodTagRelMapper;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.ItemInput;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 成分属性标签派生（服务端唯一权威，方案 §3.2）。
 *
 * <p>标签只由服务端派生，模型与客户端永不直出标签（防伪造）。派生优先级：
 * <ol>
 *   <li>库命中且有 {@code food_tag_rel} 人工标签 → 直接取（source=MANUAL）；</li>
 *   <li>库未命中 → {@code food_alias} 别名表再匹配一次（番茄→西红柿、白米饭→米饭）；</li>
 *   <li>仍未命中 → 品类 + 做法规则兜底：categoryCode=1 且名称含米/面/馒头/粥 → REFINED_CARB，
 *       cookMethod 含炸 → FRIED，名称含高淀粉蔬菜特征 → HIGH_STARCH_VEG；</li>
 *   <li>命中不了 → 不打标签（不猜），成分行标「属性未知」。</li>
 * </ol>
 *
 * <p>标签编码顺序按归因优先级稳定排序（ADDED_SUGAR &gt; REFINED_CARB &gt; HIGH_STARCH_VEG &gt; FRIED
 * &gt; HIGH_FAT_PROTEIN &gt; FIBER），便于展示与快照落库一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MealTagResolver {

    private static final List<String> TAG_ORDER = List.of(
            "ADDED_SUGAR", "REFINED_CARB", "HIGH_STARCH_VEG", "FRIED", "HIGH_FAT_PROTEIN", "FIBER");

    /** 归因优先级排序；新增/未知标签排末尾（indexOf 返回 -1 不能跑到最前）。 */
    private static final Comparator<String> TAG_PRIORITY = Comparator.comparingInt(code -> {
        int index = TAG_ORDER.indexOf(code);
        return index < 0 ? Integer.MAX_VALUE : index;
    });

    private final FoodTagRelMapper foodTagRelMapper;
    private final FoodAliasMapper foodAliasMapper;

    /** 批量派生（preview/save 链路）：就地改写 items 的 tagCodes 字段（入参为 resolver 浅拷贝后的新列表）。 */
    public void enrichTags(List<ItemInput> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        List<TagSource> sources = items.stream()
                .map(item -> new TagSource(item.getLibraryFoodId(), item.getFoodName(),
                        item.getCategoryCode(), item.getCookMethod()))
                .toList();
        List<List<String>> derived = deriveAll(sources);
        for (int i = 0; i < items.size(); i++) {
            items.get(i).setTagCodes(derived.get(i));
        }
    }

    /** 批量派生（识别 analyze 链路）：就地改写 items 的 tagCodes/tagLabels 字段。 */
    public void enrichAnalysisTags(List<MealAnalysisDtos.Item> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        List<TagSource> sources = items.stream()
                .map(item -> new TagSource(parseId(item.getLibraryFoodId()), item.getFoodName(),
                        item.getCategoryCode(), item.getCookMethod()))
                .toList();
        List<List<String>> derived = deriveAll(sources);
        for (int i = 0; i < items.size(); i++) {
            List<String> codes = derived.get(i);
            items.get(i).setTagCodes(codes);
            items.get(i).setTagLabels(codes.stream()
                    .map(code -> MealTagAttribution.TAG_NAMES.getOrDefault(code, code))
                    .toList());
        }
    }

    /** 两条链路共享的派生输入：只取标签派生所需的四个字段，避免为每种 DTO 各写一份。 */
    private record TagSource(Long libraryFoodId, String foodName, Integer categoryCode, String cookMethod) {
    }

    /** analyze 链路的 libraryFoodId 是 String（库 id 的字符串形），转回 Long 供标签关联查询；非数字视为未命中。 */
    private static Long parseId(String id) {
        if (id == null) {
            return null;
        }
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private List<List<String>> deriveAll(List<TagSource> sources) {
        Set<Long> libIds = sources.stream()
                .map(TagSource::libraryFoodId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Map<String, Long> aliasFoodId = resolveAliases(sources);
        Set<Long> allIds = new LinkedHashSet<>(libIds);
        allIds.addAll(aliasFoodId.values());

        Map<Long, List<String>> relByFood = loadRels(allIds);

        List<List<String>> out = new ArrayList<>(sources.size());
        for (TagSource source : sources) {
            // 拷贝成不可变列表：避免多个 item 共享 loadRels 里的同一个可变列表
            out.add(List.copyOf(derive(source, relByFood, aliasFoodId)));
        }
        return out;
    }

    /** 未命中库的项走别名表：归一化名 → food_id（别名表唯一键 alias_norm）。 */
    private Map<String, Long> resolveAliases(List<TagSource> sources) {
        List<String> norms = sources.stream()
                .filter(source -> source.libraryFoodId() == null)
                .map(source -> MealFoodCatalogService.normalizeName(source.foodName()))
                .filter(name -> !name.isEmpty())
                .distinct()
                .toList();
        if (norms.isEmpty()) {
            return Map.of();
        }
        List<FoodAlias> aliases = foodAliasMapper.selectList(
                new QueryWrapper<FoodAlias>().in("alias_norm", norms));
        Map<String, Long> result = new LinkedHashMap<>();
        for (FoodAlias alias : aliases) {
            result.putIfAbsent(alias.getAliasNorm(), alias.getFoodId());
        }
        return result;
    }

    /** 一次性取回所有候选 food_id 的标签，并按归因优先级排序。 */
    private Map<Long, List<String>> loadRels(Set<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<FoodTagRel> rels = foodTagRelMapper.selectList(
                new QueryWrapper<FoodTagRel>().in("food_id", ids));
        Map<Long, List<String>> result = new LinkedHashMap<>();
        for (FoodTagRel rel : rels) {
            result.computeIfAbsent(rel.getFoodId(), k -> new ArrayList<>()).add(rel.getTagCode());
        }
        result.values().forEach(tags -> tags.sort(TAG_PRIORITY));
        return result;
    }

    private List<String> derive(TagSource source, Map<Long, List<String>> relByFood, Map<String, Long> aliasFoodId) {
        if (source.libraryFoodId() != null) {
            List<String> tags = relByFood.get(source.libraryFoodId());
            if (tags != null) {
                return tags;
            }
        }
        String norm = MealFoodCatalogService.normalizeName(source.foodName());
        Long aliasId = aliasFoodId.get(norm);
        if (aliasId != null) {
            List<String> tags = relByFood.get(aliasId);
            if (tags != null) {
                return tags;
            }
        }
        return deriveByRule(source);
    }

    /** 规则兜底：只按品类 / 做法 / 名称特征，不做营养值推断。 */
    private List<String> deriveByRule(TagSource source) {
        List<String> tags = new ArrayList<>(2);
        String name = source.foodName() == null ? "" : source.foodName();
        Integer cat = source.categoryCode();

        if (Integer.valueOf(1).equals(cat)
                && (name.contains("米") || name.contains("面") || name.contains("馒头") || name.contains("粥"))) {
            tags.add("REFINED_CARB");
        }
        if (name.contains("土豆") || name.contains("马铃薯") || name.contains("山药")
                || name.contains("芋头") || name.contains("莲藕") || name.contains("玉米") || name.contains("豌豆")) {
            tags.add("HIGH_STARCH_VEG");
        }
        if (source.cookMethod() != null && source.cookMethod().contains("炸")) {
            tags.add("FRIED");
        }
        tags.sort(TAG_PRIORITY);
        return tags;
    }
}

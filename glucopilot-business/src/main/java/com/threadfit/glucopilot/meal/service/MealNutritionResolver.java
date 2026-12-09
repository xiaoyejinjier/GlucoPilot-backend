package com.threadfit.glucopilot.meal.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.threadfit.glucopilot.ai.business.meal.service.MealFoodCatalogService;
import com.threadfit.glucopilot.food.entity.FoodNutrition;
import com.threadfit.glucopilot.food.mapper.FoodNutritionMapper;
import com.threadfit.glucopilot.meal.attribution.service.MealTagResolver;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.ItemInput;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 餐食明细归一化（阶段 2b-1）。
 *
 * <p><b>只读</b>：只查 {@code food_nutrition}，不建草稿、不补图片、不写库、不读血糖。
 * 取行规则不在这里重写，统一走 {@link MealFoodCatalogService#pickBest}，
 * 否则识别链路与保存链路会出现"同一食物两种结论"的漂移。
 *
 * <h2>两条调用路径的策略差异（由 clientValuesFirst 决定，不写死）</h2>
 * <ul>
 *   <li><b>preview（clientValuesFirst=true）</b>：客户端送来的非空值一律保留，只补 null。
 *       预览没有服务端识别结果，客户端值就是唯一事实来源，也不存在伪造动机。</li>
 *   <li><b>save（clientValuesFirst=false）</b>：库内命中结果覆盖客户端值，防止伪造。
 *       <b>例外</b>：{@code userCorrected=1} 的明细按客户端值优先处理，
 *       否则用户手工修正会被库值顶掉（与「人工修正」语义矛盾）。
 *       {@code confidence} 例外——服务端在这里拿不到可信置信度，
 *       它必须由「分析快照」提供，因此本方法在 save 模式下<b>不填也不改 confidence</b>。</li>
 * </ul>
 *
 * <h2>per100gGL 已下线（M1，2026-12-07）</h2>
 * per100gGL 曾作为判定主指标（GI × 每100g碳水 / 100），现由「成分属性标签 + 归因」取代。
 * <ul>
 *   <li>{@code per100gGl} / {@code giSource} / {@code giReliability} 三字段<b>只停填、不删除</b>，
 *       恒为 null，保留是为了历史快照只读时字段不消失。</li>
 *   <li>碳水密度 {@code carbsPer100g} 仍一律取库值：它是归因「信息不足」判定的数据源，不能随 GL 一起删。</li>
 *   <li>标签派生不在本类，统一由 {@link MealTagResolver} 在归一化末尾回填。</li>
 * </ul>
 *
 * <h2>已知边界</h2>
 * 现网食物库仅 21 条且全部已上架（2026-11-19 实测），因此 PENDING_REVIEW 分支只能在单测里覆盖。
 * 旧客户端不带分析引用时，调用方应 fallback 到"仅按 libraryStatus != AVAILABLE 判定低置信"。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MealNutritionResolver {

    /**
     * 单次 IN 的上限。防止将来食物库膨胀后，一次解析把整表拉进内存或触发全表扫描。
     * 超出上限的明细按"未命中"处理（保持零写入、不报错）。
     */
    static final int MAX_IN_SIZE = 500;

    private static final String CARBS_PER_100G_MISSING = "每100g碳水";
    private static final String LIBRARY_UNMATCHED = "食品库未匹配";

    private final FoodNutritionMapper foods;
    private final MealTagResolver tagResolver;

    /**
     * 归一化明细。返回新列表，元素为入参对象的浅拷贝结果（入参本身不被修改，避免调用方拿到被改写的请求体）。
     */
    public List<ItemInput> resolve(List<ItemInput> items, boolean clientValuesFirst) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<ItemInput> targets = items.stream().filter(Objects::nonNull)
                .map(MealNutritionResolver::copyOf).toList();

        // 第 1 次查询：按 libraryFoodId 批量取
        Set<Long> ids = targets.stream().map(ItemInput::getLibraryFoodId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        List<Long> idList = ids.stream().limit(MAX_IN_SIZE).toList();
        Map<Long, FoodNutrition> byId = idList.isEmpty() ? Map.of()
                : foods.selectList(new QueryWrapper<FoodNutrition>().in("id", idList))
                .stream().collect(Collectors.toMap(FoodNutrition::getId, Function.identity(), (a, b) -> a));

        // 第 2 次查询：按归一化名称批量取（ID 命中不到的项才需要）
        List<String> names = targets.stream()
                .filter(item -> item.getLibraryFoodId() == null || !byId.containsKey(item.getLibraryFoodId()))
                .map(item -> MealFoodCatalogService.normalizeName(item.getFoodName()))
                .filter(name -> !name.isEmpty())
                .distinct().limit(MAX_IN_SIZE).toList();
        Map<String, List<FoodNutrition>> byName = names.isEmpty() ? Map.of()
                : foods.selectList(new QueryWrapper<FoodNutrition>().in("food_name", names))
                .stream().collect(Collectors.groupingBy(FoodNutrition::getFoodName, LinkedHashMap::new, Collectors.toList()));

        List<ItemInput> resolved = new ArrayList<>(targets.size());
        for (ItemInput item : targets) {
            FoodNutrition row = find(item, byId, byName);
            resolved.add(enrich(row, apply(item, row, clientValuesFirst)));
        }
        tagResolver.enrichTags(resolved);
        return resolved;
    }

    private FoodNutrition find(ItemInput item, Map<Long, FoodNutrition> byId, Map<String, List<FoodNutrition>> byName) {
        if (item.getLibraryFoodId() != null) {
            FoodNutrition hit = byId.get(item.getLibraryFoodId());
            if (hit != null) {
                return hit;
            }
        }
        String name = MealFoodCatalogService.normalizeName(item.getFoodName());
        return MealFoodCatalogService.pickBest(byName.get(name), normalizeCategory(item.getCategoryCode()));
    }

    /** 与识别链路一致：分类为空或越界时按 9（零食及其他）处理，保证两边取行结果相同。 */
    private static int normalizeCategory(Integer categoryCode) {
        return categoryCode == null || categoryCode < 1 || categoryCode > 9 ? 9 : categoryCode;
    }

    private ItemInput apply(ItemInput item, FoodNutrition row, boolean clientValuesFirst) {
        // save 模式下人工修正项按客户端值优先，防止用户修正被库值顶掉
        boolean clientFirst = clientValuesFirst || Boolean.TRUE.equals(item.getUserCorrected());
        boolean matched = row != null;
        boolean available = matched && Integer.valueOf(1).equals(row.getShelfStatus());
        item.setLibraryStatus(!matched ? "UNRESOLVED" : available ? "AVAILABLE" : "PENDING_REVIEW");

        if (clientFirst) {
            if (!matched) {
                // 有意行为（非遗漏）：preview/save 遇到库内不存在的 libraryFoodId 一律清空为 null，
                // 并配 libraryStatus=UNRESOLVED；保留悬空引用会让「未命中营养库」与「有库条目」自相矛盾。
                item.setLibraryFoodId(null);
            } else if (item.getLibraryFoodId() == null) {
                item.setLibraryFoodId(row.getId());
            }
            if (item.getCategoryCode() == null && matched && row.getCategoryCode() != null) {
                item.setCategoryCode(row.getCategoryCode());
            }
            if (item.getGiValue() == null && matched) {
                item.setGiValue(row.getGiValue());
            }
            if (item.getNutritionSource() == null) {
                item.setNutritionSource(matched ? sourceOf(row) : "UNKNOWN");
            }
            // confidence 原样保留
            return item;
        }

        if (matched) {
            item.setLibraryFoodId(row.getId());
            if (row.getCategoryCode() != null) {
                item.setCategoryCode(row.getCategoryCode());
            }
            item.setGiValue(row.getGiValue());
            item.setNutritionSource(sourceOf(row));
        } else {
            item.setLibraryFoodId(null);
            item.setGiValue(null);
            item.setNutritionSource("UNKNOWN");
        }
        // confidence：save 路径由调用方以分析快照注入，此处不动
        return item;
    }

    /**
     * 判定字段回填：碳水密度取库值、GL 附属字段清空、缺失字段标记。
     * <p>apply 只管「值归一化」；本方法管「判定输入」，两者分离便于单测覆盖缺失字段口径。
     */
    private ItemInput enrich(FoodNutrition row, ItemInput item) {
        boolean matched = row != null;

        // 碳水密度一律取库值（保留：归因 INSUFFICIENT 判定的数据源，不能随 GL 一起删）
        item.setCarbsPer100g(matched ? row.getCarbsPer100g() : null);
        // 每100g热量只做展示快照，不参与判定；未命中库时留空，由保存链路按份量反算
        item.setCaloriesPer100g(matched ? row.getCaloriesPer100g() : null);

        // per100gGL 下线（M1）：不再计算，字段保留标 @Deprecated，只停填不停用。
        // giSource / giReliability 是 GL 的附属字段，同步停填；giValue 本身保留（历史快照只读）。
        item.setPer100gGl(null);
        item.setGiSource(null);
        item.setGiReliability(null);

        // missingFields 独立填充（保留）：服务适食引擎 TAG 规则的 UNKNOWN 档与归因 INSUFFICIENT 判定。
        // GI 不再标记：GL 下线后 GI 不参与任何规则，继续标会让前端显示「信息不足：GI」这类误导项。
        List<String> missing = new ArrayList<>(2);
        if (!matched) {
            missing.add(LIBRARY_UNMATCHED);
        }
        if (item.getCarbsPer100g() == null) {
            missing.add(CARBS_PER_100G_MISSING);
        }
        item.setMissingFields(missing.isEmpty() ? null : missing);
        return item;
    }

    private static String sourceOf(FoodNutrition row) {
        return "AI_ESTIMATE".equals(row.getNutritionSource()) ? "AI_ESTIMATE" : "LIBRARY";
    }

    /** 浅拷贝：resolver 会改写明细字段，不应污染调用方的请求对象（尤其是幂等重试会复用同一请求体）。 */
    private static ItemInput copyOf(ItemInput source) {
        ItemInput target = new ItemInput();
        target.setFoodId(source.getFoodId());
        target.setLibraryFoodId(source.getLibraryFoodId());
        target.setFoodName(source.getFoodName());
        target.setCategoryCode(source.getCategoryCode());
        target.setWeightG(source.getWeightG());
        target.setCarbsG(source.getCarbsG());
        target.setCaloriesKcal(source.getCaloriesKcal());
        target.setGiValue(source.getGiValue());
        target.setCarbsPer100g(source.getCarbsPer100g());
        target.setCaloriesPer100g(source.getCaloriesPer100g());
        target.setPer100gGl(source.getPer100gGl());
        target.setGiSource(source.getGiSource());
        target.setGiReliability(source.getGiReliability());
        target.setMissingFields(source.getMissingFields());
        target.setNutritionSource(source.getNutritionSource());
        target.setConfidence(source.getConfidence());
        target.setUserCorrected(source.getUserCorrected());
        target.setLibraryStatus(source.getLibraryStatus());
        // 三样展示字段与营养无关，resolver 不改它们，但必须原样带过去：
        // 保存链路把 copyOf 的结果直接写给 meal_food_item，漏一行就等于用户看到的菜品名/角色/做法全丢。
        target.setDishName(source.getDishName());
        target.setRole(source.getRole());
        target.setCookMethod(source.getCookMethod());
        target.setTagCodes(source.getTagCodes());
        return target;
    }
}

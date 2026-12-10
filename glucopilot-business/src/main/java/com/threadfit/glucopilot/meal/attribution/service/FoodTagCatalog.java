package com.threadfit.glucopilot.meal.attribution.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.threadfit.glucopilot.meal.attribution.engine.MealTagAttribution;
import com.threadfit.glucopilot.meal.attribution.entity.FoodTag;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodTagMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 标签字典只读视图：把 food_tag 一次读成内存快照，供派生、归因、展示共用。
 *
 * <p>改造前标签名与归因顺序硬编码在 {@link MealTagAttribution}，新增编码只能显示原始 code；
 * 改为读字典后，改名/停用/优先级调整立即生效。标签表极小，每次请求直查一次即可，
 * 不做本地缓存（避免运营改了字典还要等失效）。
 */
@Component
@RequiredArgsConstructor
public class FoodTagCatalog {

    private final FoodTagMapper foodTagMapper;

    /** 字典快照：{@code ordered} 按 priority、id 升序，与前端展示顺序一致。 */
    public record Snapshot(List<FoodTag> ordered, Map<String, FoodTag> byCode) {

        /** 展示名；字典里没有的历史编码回退为编码本身，避免出现空白。 */
        public String nameOf(String code) {
            FoodTag tag = byCode.get(code);
            return tag == null ? code : tag.getTagName();
        }

        /** 编码列表 → 展示名列表，保持入参顺序（快照顺序已由派生链路排好）。 */
        public List<String> labelsOf(List<String> codes) {
            if (codes == null || codes.isEmpty()) {
                return List.of();
            }
            return codes.stream().map(this::nameOf).toList();
        }

        /** 启用中的编码集合：派生时用它过滤停用标签。 */
        public Set<String> enabledCodes() {
            Set<String> codes = new LinkedHashSet<>();
            for (FoodTag tag : ordered) {
                if (Integer.valueOf(1).equals(tag.getIsEnabled())) {
                    codes.add(tag.getTagCode());
                }
            }
            return codes;
        }

        /** 编码 → 展示名（含停用），供纯函数组件（成分卡组装）使用。 */
        public Map<String, String> names() {
            Map<String, String> names = new LinkedHashMap<>();
            for (FoodTag tag : ordered) {
                names.put(tag.getTagCode(), tag.getTagName());
            }
            return names;
        }

        /** 归因引擎所需的动态档位：风险顺序、展示名、文案模板全部来自字典。 */
        public MealTagAttribution.TagProfile profile() {
            List<String> risk = ordered.stream()
                    .filter(tag -> "RISK".equals(tag.getDirection()))
                    .map(FoodTag::getTagCode)
                    .toList();
            List<String> nonRisk = ordered.stream()
                    .filter(tag -> !"RISK".equals(tag.getDirection()))
                    .map(FoodTag::getTagCode)
                    .toList();
            Map<String, String> names = new LinkedHashMap<>();
            Map<String, String> copyTpls = new LinkedHashMap<>();
            for (FoodTag tag : ordered) {
                names.put(tag.getTagCode(), tag.getTagName());
                if (tag.getCopyTpl() != null && !tag.getCopyTpl().isBlank()) {
                    copyTpls.put(tag.getTagCode(), tag.getCopyTpl());
                }
            }
            return new MealTagAttribution.TagProfile(risk, nonRisk, names, copyTpls);
        }
    }

    /** 读取全量字典（含停用）：停用标签仍需出现在历史归因与食物回显里。 */
    public Snapshot load() {
        List<FoodTag> rows = foodTagMapper.selectList(
                new LambdaQueryWrapper<FoodTag>()
                        .orderByAsc(FoodTag::getPriority)
                        .orderByAsc(FoodTag::getId));
        Map<String, FoodTag> byCode = new LinkedHashMap<>();
        for (FoodTag tag : rows) {
            byCode.putIfAbsent(tag.getTagCode(), tag);
        }
        return new Snapshot(List.copyOf(rows), Map.copyOf(byCode));
    }

    /** 展示名映射（含停用），供纯函数组件（如成分卡组装）使用。 */
    public Map<String, String> names() {
        return load().names();
    }
}

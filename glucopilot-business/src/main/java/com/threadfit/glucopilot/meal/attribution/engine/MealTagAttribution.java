package com.threadfit.glucopilot.meal.attribution.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 餐食血糖归因纯函数（无 Spring 依赖、不读 DB、不写库）。
 *
 * <p>与 {@code SuitabilityRuleEngine} 并存：适食 tier 回答「该不该吃」（V101 口径），
 * 本类只回答「这一餐升幅偏高，与哪些成分常见相关」，服务统计页归因卡片（方案 §5）。
 *
 * <h2>三态</h2>
 * <ul>
 *   <li>{@code CLEAR_RISK}：至少一个 RISK 标签命中；</li>
 *   <li>{@code NO_CLEAR_RISK}：无 RISK 标签，且成分信息充分（未命中库占比 &le; 50%）；</li>
 *   <li>{@code INSUFFICIENT}：无 RISK 标签，且未命中库占比 &gt; 50%——必须保留第三态，
 *       不能输出「无风险」给用户错误的安心感。</li>
 * </ul>
 *
 * <h2>约束</h2>
 * <ul>
 *   <li>不做数值打分、不叠加「风险分」：只做定性陈述。</li>
 *   <li>优先级只用于文案排序，不改变结论强度：
 *       ADDED_SUGAR &gt; REFINED_CARB &gt; HIGH_STARCH_VEG &gt; FRIED &gt; HIGH_FAT_PROTEIN &gt; FIBER。</li>
 *   <li>归因只做线索，用「常见于 / 相关 / 可留意」，禁止「导致 / 元凶 / 原因」（文案红线由 §6 文案层兜底）。</li>
 * </ul>
 */
public final class MealTagAttribution {

    public static final String LEVEL_CLEAR_RISK = "CLEAR_RISK";
    public static final String LEVEL_NO_CLEAR_RISK = "NO_CLEAR_RISK";
    public static final String LEVEL_INSUFFICIENT = "INSUFFICIENT";

    /** RISK 标签，按归因排序优先级升序（先出现的更优先）。 */
    private static final List<String> RISK_ORDER = List.of(
            "ADDED_SUGAR", "REFINED_CARB", "HIGH_STARCH_VEG", "FRIED");

    /** 正向 / 中立标签：用于「无明确风险」场景的正面陈述（不单独触发 RISK）。 */
    private static final List<String> NON_RISK_ORDER = List.of("HIGH_FAT_PROTEIN", "FIBER");

    /** 内置六个编码的展示名：仅作为「字典不可用」时的兜底，正常链路一律以 food_tag 为准。 */
    public static final Map<String, String> TAG_NAMES = Map.of(
            "HIGH_STARCH_VEG", "高淀粉蔬菜",
            "ADDED_SUGAR", "添加糖",
            "REFINED_CARB", "精制主食",
            "FRIED", "油炸",
            "HIGH_FAT_PROTEIN", "高蛋白",
            "FIBER", "膳食纤维");

    private MealTagAttribution() {
    }

    /**
     * 归因档位（全部由入参提供，引擎不再内嵌业务名称）。
     *
     * @param riskCodes    触发 {@code CLEAR_RISK} 的标签，按 priority 升序
     * @param nonRiskCodes 正向/中立标签，按 priority 升序
     * @param names        tag_code → 展示名
     * @param copyTpls     tag_code → 文案模板，支持 {@code {foodNames}}，缺失时按名称兜底
     */
    public record TagProfile(List<String> riskCodes,
                             List<String> nonRiskCodes,
                             Map<String, String> names,
                             Map<String, String> copyTpls) {
    }

    /** 无字典时的内置档位：保证纯函数与单测不依赖 DB。 */
    public static final TagProfile DEFAULT_PROFILE =
            new TagProfile(RISK_ORDER, NON_RISK_ORDER, TAG_NAMES, Map.of());

    /** 归因输入：单个成分行。 */
    public record Input(String foodName, String dishName, List<String> tagCodes, boolean libraryMatched) {
    }

    /** 驱动成分：一个标签 + 命中它的成分名列表（去重、按出现顺序）+ 可直接展示的归因文案。 */
    public record Driver(String tagCode, String tagName, List<String> foodNames, String copyText) {
    }

    /** 归因输出。 */
    public record Attribution(String level, List<Driver> drivers, String copyKey) {
    }

    public static Attribution evaluate(List<Input> inputs) {
        return evaluate(inputs, DEFAULT_PROFILE);
    }

    public static Attribution evaluate(List<Input> inputs, TagProfile profile) {
        if (inputs == null || inputs.isEmpty()) {
            return new Attribution(LEVEL_INSUFFICIENT, List.of(), LEVEL_INSUFFICIENT);
        }
        TagProfile effective = profile == null ? DEFAULT_PROFILE : profile;

        Map<String, List<String>> riskHits = collectByTag(inputs, effective.riskCodes());
        if (!riskHits.isEmpty()) {
            return new Attribution(LEVEL_CLEAR_RISK, toDrivers(riskHits, effective), LEVEL_CLEAR_RISK);
        }

        long unmatched = inputs.stream().filter(input -> !input.libraryMatched()).count();
        if (unmatched * 2L > inputs.size()) {
            return new Attribution(LEVEL_INSUFFICIENT, List.of(), LEVEL_INSUFFICIENT);
        }

        Map<String, List<String>> nonRiskHits = collectByTag(inputs, effective.nonRiskCodes());
        return new Attribution(LEVEL_NO_CLEAR_RISK, toDrivers(nonRiskHits, effective), LEVEL_NO_CLEAR_RISK);
    }

    /** 按给定优先级顺序收集命中该标签的成分名（跳过未命中的标签，保持顺序稳定）。 */
    private static Map<String, List<String>> collectByTag(List<Input> inputs, List<String> order) {
        Map<String, List<String>> hits = new LinkedHashMap<>();
        for (String tag : order) {
            List<String> names = new ArrayList<>();
            for (Input input : inputs) {
                if (input.tagCodes() != null && input.tagCodes().contains(tag)) {
                    if (input.foodName() != null && !names.contains(input.foodName())) {
                        names.add(input.foodName());
                    }
                }
            }
            if (!names.isEmpty()) {
                hits.put(tag, names);
            }
        }
        return hits;
    }

    private static List<Driver> toDrivers(Map<String, List<String>> hits, TagProfile profile) {
        List<Driver> drivers = new ArrayList<>(hits.size());
        hits.forEach((tag, names) -> {
            String tagName = profile.names().getOrDefault(tag, tag);
            drivers.add(new Driver(tag, tagName, names, copyTextOf(tag, tagName, names, profile)));
        });
        return drivers;
    }

    /** 文案优先用字典 copy_tpl；没有模板时按「名称（成分名）」兜底，保证前端总有可展示文本。 */
    private static String copyTextOf(String tag, String tagName, List<String> names, TagProfile profile) {
        String joined = String.join("、", names);
        String tpl = profile.copyTpls().get(tag);
        if (tpl == null || tpl.isBlank()) {
            return tagName + "（" + joined + "）";
        }
        return tpl.replace("{foodNames}", joined);
    }
}

package com.threadfit.glucopilot.meal.suitability.engine;

import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.ItemInput;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.MealAdvice;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.MealContext;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.StructureFinding;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 整餐结构 + 情境判定引擎（纯函数）：不看 Spring、不读 DB、不写库。
 *
 * <h2>职责边界</h2>
 * 单项「该不该吃」由 {@link SuitabilityRuleEngine} 负责；本引擎只回答它答不了的两件事：
 * <ol>
 *   <li><b>整餐结构</b>：主食是否过量、有没有蔬菜、有没有蛋白质、是否把高淀粉蔬菜当菜；</li>
 *   <li><b>情境</b>：餐前血糖是否偏高（阈值按 diabetesType 分档）、这一餐是正餐还是加餐。</li>
 * </ol>
 *
 * <h2>输出：1 条主结论 + 最多 2 条次要提示</h2>
 * 优先级固定为「安全 &gt; 结构缺失 &gt; 单项标签 &gt; 正向结论」：血糖异常排在结构问题之前，
 * 因为血糖是当下最需要处理的；正向结论只在一条问题都没有时出现。
 *
 * <h2>加餐：只判风险标签，不做结构判定</h2>
 * 加餐没有「主食/蔬菜/蛋白质」的完整结构，套用餐盘结构只会给出错误建议。
 * 因此 {@code mealType=SNACK} 时只看单项标签风险，输出一条轻量话术。
 *
 * <h2>阈值与文案</h2>
 * 阈值来自 {@link MealStructureThresholds}（DB 配置），文案来自 {@code meal_suitability_config}
 * 的 {@code struct_<code>_lead} / {@code struct_<code>_action}；两者缺失时用本类兜底，
 * 保证前端永远拿到可展示的三段式文案。
 */
public final class MealStructureEngine {

    // ---------- 建议编码 ----------
    public static final String CODE_GLUCOSE_HIGH = "GLUCOSE_HIGH";
    public static final String CODE_GLUCOSE_WARN = "GLUCOSE_WARN";
    public static final String CODE_STAPLE_OVER = "STAPLE_OVER";
    public static final String CODE_NO_VEG = "NO_VEG";
    public static final String CODE_NO_PROTEIN = "NO_PROTEIN";
    public static final String CODE_STARCH_VEG_AS_DISH = "STARCH_VEG_AS_DISH";
    public static final String CODE_ITEM_HIGH = "ITEM_HIGH";
    public static final String CODE_ITEM_MODERATE = "ITEM_MODERATE";
    public static final String CODE_INFO_MISSING = "INFO_MISSING";
    public static final String CODE_LOW_CONFIDENCE = "LOW_CONFIDENCE";
    public static final String CODE_BALANCED = "BALANCED";
    public static final String CODE_SNACK_RISK = "SNACK_RISK";
    public static final String CODE_SNACK_OK = "SNACK_OK";

    // ---------- 来源域 ----------
    public static final String SCOPE_MEAL = "MEAL";
    public static final String SCOPE_ITEM = "ITEM";
    public static final String SCOPE_GLUCOSE = "GLUCOSE";
    public static final String SCOPE_SNACK = "SNACK";

    /** 餐次类型：正餐（做结构判定） */
    public static final String MEAL_TYPE_MAIN = "MAIN_MEAL";
    /** 餐次类型：加餐/非三餐节点（只判风险标签） */
    public static final String MEAL_TYPE_SNACK = "SNACK";

    /** 最多输出的建议条数：1 主 + 2 次（前端折叠次要两条）。 */
    public static final int MAX_ADVICES = 3;

    /** 高淀粉蔬菜标签（与 MealTagAttribution 的 TAG 编码一致）。 */
    private static final String TAG_HIGH_STARCH_VEG = "HIGH_STARCH_VEG";

    private static final String LEVEL_HIGH = "HIGH";
    private static final String LEVEL_MODERATE = "MODERATE";
    private static final String LEVEL_LOW = "LOW";
    private static final String LEVEL_UNKNOWN = "UNKNOWN";

    /** 展示名：只用于「查看依据」的标题；建议正文落库，名称在代码里保持稳定。 */
    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry(CODE_GLUCOSE_HIGH, "餐前血糖过高"),
            Map.entry(CODE_GLUCOSE_WARN, "餐前血糖偏高"),
            Map.entry(CODE_STAPLE_OVER, "主食偏多"),
            Map.entry(CODE_NO_VEG, "缺少蔬菜"),
            Map.entry(CODE_NO_PROTEIN, "缺少蛋白质"),
            Map.entry(CODE_STARCH_VEG_AS_DISH, "高淀粉蔬菜当菜"),
            Map.entry(CODE_ITEM_HIGH, "高负担成分"),
            Map.entry(CODE_ITEM_MODERATE, "建议适量的成分"),
            Map.entry(CODE_INFO_MISSING, "信息不足"),
            Map.entry(CODE_LOW_CONFIDENCE, "识别待确认"),
            Map.entry(CODE_BALANCED, "结构较均衡"),
            Map.entry(CODE_SNACK_RISK, "加餐风险成分"),
            Map.entry(CODE_SNACK_OK, "加餐无明显风险"));

    /** 配置文案缺失时的兜底（与 V130 种子文案同义）。 */
    private static final Map<String, String[]> FALLBACK_TEXTS = Map.ofEntries(
            Map.entry(CODE_GLUCOSE_HIGH, new String[]{
                    "本餐餐前血糖过高（{glucose} mmol/L）",
                    "建议先与医生确认当餐安排，主食减量、先吃蔬菜与蛋白质"}),
            Map.entry(CODE_GLUCOSE_WARN, new String[]{
                    "本餐餐前血糖偏高（{glucose} mmol/L）",
                    "建议主食减量、先吃蔬菜和蛋白质，餐后按需复测"}),
            Map.entry(CODE_STAPLE_OVER, new String[]{
                    "本餐主食偏多",
                    "建议主食减量，先吃蔬菜和蛋白质再吃主食"}),
            Map.entry(CODE_NO_VEG, new String[]{
                    "本餐缺少蔬菜",
                    "建议加一份绿叶菜，按「菜→蛋白质→主食」的顺序吃"}),
            Map.entry(CODE_NO_PROTEIN, new String[]{
                    "本餐缺少蛋白质",
                    "建议加一个鸡蛋、一份豆制品或一杯牛奶"}),
            Map.entry(CODE_STARCH_VEG_AS_DISH, new String[]{
                    "本餐把高淀粉蔬菜当成了菜",
                    "建议把土豆、山药、藕等算进主食量，并相应减少主食"}),
            Map.entry(CODE_ITEM_HIGH, new String[]{
                    "本餐有 {itemCount} 项需要留意",
                    "建议这些食物少量食用或换用升糖负担更低的版本"}),
            Map.entry(CODE_ITEM_MODERATE, new String[]{
                    "本餐有 {itemCount} 项建议适量",
                    "建议控制这些食物的份量，并搭配蔬菜和蛋白质"}),
            Map.entry(CODE_INFO_MISSING, new String[]{
                    "本餐有 {itemCount} 项信息不足",
                    "建议补充克重或改用食品库食物后再看结论"}),
            Map.entry(CODE_LOW_CONFIDENCE, new String[]{
                    "本餐有 {itemCount} 项识别待确认",
                    "建议先确认食物名称与份量，结论会更准确"}),
            Map.entry(CODE_BALANCED, new String[]{
                    "本餐结构较均衡",
                    "保持蔬菜、蛋白质与主食的搭配即可"}),
            Map.entry(CODE_SNACK_RISK, new String[]{
                    "本次加餐含需要留意的成分",
                    "建议少量食用，并注意与下一餐的间隔"}),
            Map.entry(CODE_SNACK_OK, new String[]{
                    "本次加餐未见明显需要留意的成分",
                    "注意与下一餐的间隔即可"}));

    /** 严重度：与单项 tier 同一套词汇，前端可直接复用颜色。 */
    private static final Map<String, String> LEVELS = Map.ofEntries(
            Map.entry(CODE_GLUCOSE_HIGH, LEVEL_HIGH),
            Map.entry(CODE_GLUCOSE_WARN, LEVEL_MODERATE),
            Map.entry(CODE_STAPLE_OVER, LEVEL_MODERATE),
            Map.entry(CODE_NO_VEG, LEVEL_MODERATE),
            Map.entry(CODE_NO_PROTEIN, LEVEL_MODERATE),
            Map.entry(CODE_STARCH_VEG_AS_DISH, LEVEL_MODERATE),
            Map.entry(CODE_ITEM_HIGH, LEVEL_HIGH),
            Map.entry(CODE_ITEM_MODERATE, LEVEL_MODERATE),
            Map.entry(CODE_INFO_MISSING, LEVEL_UNKNOWN),
            Map.entry(CODE_LOW_CONFIDENCE, LEVEL_UNKNOWN),
            Map.entry(CODE_BALANCED, LEVEL_LOW),
            Map.entry(CODE_SNACK_RISK, LEVEL_MODERATE),
            Map.entry(CODE_SNACK_OK, LEVEL_LOW));

    /** 优先级：数字越小越靠前；前 3 条进 advices，其余只进依据。 */
    private static final Map<String, Integer> PRIORITIES = Map.ofEntries(
            Map.entry(CODE_GLUCOSE_HIGH, 10),
            Map.entry(CODE_GLUCOSE_WARN, 20),
            Map.entry(CODE_STAPLE_OVER, 30),
            Map.entry(CODE_NO_VEG, 40),
            Map.entry(CODE_NO_PROTEIN, 50),
            Map.entry(CODE_STARCH_VEG_AS_DISH, 60),
            Map.entry(CODE_ITEM_HIGH, 70),
            Map.entry(CODE_ITEM_MODERATE, 80),
            Map.entry(CODE_INFO_MISSING, 90),
            Map.entry(CODE_LOW_CONFIDENCE, 100),
            Map.entry(CODE_BALANCED, 200),
            Map.entry(CODE_SNACK_RISK, 30),
            Map.entry(CODE_SNACK_OK, 200));

    private static final Pattern ITEM_COUNT = Pattern.compile("(\\d+) 项");
    private static final Pattern PRE_MEAL_GLUCOSE = Pattern.compile("餐前血糖 (\\d+(?:\\.\\d+)?)");

    /** 判定结果：建议（已按优先级排序并截断到 3 条）+ 全部命中的结构明细。 */
    public record Result(List<MealAdvice> advices, List<StructureFinding> findings) {
    }

    /**
     * 评估整餐。
     *
     * @param items      归一化后的明细（与 {@code tiers} 同序、同长度）
     * @param tiers      单项档位（{@link SuitabilityRuleEngine} 的输出，按同一顺序）
     * @param context    情境（餐次类型 / 餐前血糖 / 糖尿病类型）；null 视为正餐、无血糖
     * @param thresholds 阈值
     * @param texts      文案配置（key = struct_&lt;code&gt;_lead / struct_&lt;code&gt;_action）
     * @param disclaimer 免责声明，拼进每条建议的依据句
     */
    public Result evaluate(List<ItemInput> items,
                           List<String> tiers,
                           MealContext context,
                           MealStructureThresholds thresholds,
                           Map<String, String> texts,
                           String disclaimer) {
        List<ItemInput> safeItems = items == null ? List.of() : items;
        List<String> safeTiers = tiers == null ? List.of() : tiers;
        MealStructureThresholds th = thresholds == null ? MealStructureThresholds.defaults() : thresholds;
        MealContext ctx = context == null ? new MealContext() : context;

        List<Candidate> candidates = MEAL_TYPE_SNACK.equals(ctx.getMealType())
                ? evaluateSnack(safeItems, safeTiers)
                : evaluateMainMeal(safeItems, safeTiers, ctx, th);

        candidates.sort(Comparator.comparingInt(Candidate::priority).thenComparing(Candidate::code));

        List<MealAdvice> advices = new ArrayList<>();
        for (int i = 0; i < Math.min(MAX_ADVICES, candidates.size()); i++) {
            advices.add(toAdvice(candidates.get(i), i == 0, texts, disclaimer));
        }
        List<StructureFinding> findings = candidates.stream().map(MealStructureEngine::toFinding).toList();
        return new Result(advices, findings);
    }

    // ------------------------------------------------------------------
    // 正餐：血糖 → 结构 → 单项 → 信息 → 正向
    // ------------------------------------------------------------------
    private List<Candidate> evaluateMainMeal(List<ItemInput> items, List<String> tiers,
                                             MealContext ctx, MealStructureThresholds th) {
        List<Candidate> candidates = new ArrayList<>();

        // 1) 安全：餐前血糖（未记录则不判，不拿别的时段凑）
        BigDecimal preMeal = ctx.getPreMealGlucose();
        if (preMeal != null) {
            int type = MealStructureThresholds.normalizeType(ctx.getDiabetesType());
            BigDecimal high = th.glucoseHigh(type);
            BigDecimal warn = th.glucoseWarn(type);
            if (preMeal.compareTo(high) >= 0) {
                candidates.add(new Candidate(CODE_GLUCOSE_HIGH, SCOPE_GLUCOSE,
                        "餐前血糖 " + plain(preMeal) + " mmol/L（≥" + plain(high) + "）"));
            } else if (preMeal.compareTo(warn) >= 0) {
                candidates.add(new Candidate(CODE_GLUCOSE_WARN, SCOPE_GLUCOSE,
                        "餐前血糖 " + plain(preMeal) + " mmol/L（≥" + plain(warn) + "）"));
            }
        }

        Totals totals = totalsOf(items, th);

        // 2) 结构：主食过量（克重 > 上限 或 主食碳水占比 ≥ 上限，取或）
        if (totals.stapleOverWeight(th) || totals.stapleOverRatio(th)) {
            candidates.add(new Candidate(CODE_STAPLE_OVER, SCOPE_MEAL, stapleDetail(totals, th)));
        }

        // 3) 结构缺失：无蔬菜（碳水太低的一餐不提示）、无蛋白质（仅正餐）
        if (!totals.hasVeg() && totals.totalCarbs() != null
                && totals.totalCarbs().compareTo(th.vegRequiredCarbMinG()) > 0) {
            candidates.add(new Candidate(CODE_NO_VEG, SCOPE_MEAL,
                    "未识别到蔬菜，整餐碳水 " + plain(totals.totalCarbs()) + "g（>"
                            + plain(th.vegRequiredCarbMinG()) + "g）"));
        }
        if (!totals.hasProtein()) {
            candidates.add(new Candidate(CODE_NO_PROTEIN, SCOPE_MEAL, "未识别到肉蛋、奶或豆制品"));
        }

        // 4) 结构：高淀粉蔬菜当菜（有 HIGH_STARCH_VEG 标签即提示按主食计）
        List<String> starchVegNames = namesOfTag(items, TAG_HIGH_STARCH_VEG);
        if (!starchVegNames.isEmpty()) {
            candidates.add(new Candidate(CODE_STARCH_VEG_AS_DISH, SCOPE_MEAL,
                    joinNames(starchVegNames) + " 建议计入主食"));
        }

        // 5) 单项标签：HIGH 优先于 MODERATE（同一条建议里不混两档）
        List<String> highNames = namesOfTier(items, tiers, SuitabilityRuleEngine.TIER_HIGH);
        List<String> moderateNames = namesOfTier(items, tiers, SuitabilityRuleEngine.TIER_MODERATE);
        if (!highNames.isEmpty()) {
            candidates.add(new Candidate(CODE_ITEM_HIGH, SCOPE_ITEM,
                    highNames.size() + " 项：" + joinNames(highNames)));
        } else if (!moderateNames.isEmpty()) {
            candidates.add(new Candidate(CODE_ITEM_MODERATE, SCOPE_ITEM,
                    moderateNames.size() + " 项：" + joinNames(moderateNames)));
        }

        // 6) 信息充分性：UNKNOWN（库未命中/缺营养）、低置信（置信度低于门槛）
        List<String> unknownNames = namesOfTier(items, tiers, SuitabilityRuleEngine.TIER_UNKNOWN);
        if (!unknownNames.isEmpty()) {
            candidates.add(new Candidate(CODE_INFO_MISSING, SCOPE_MEAL,
                    unknownNames.size() + " 项：" + joinNames(unknownNames)));
        }
        List<String> lowConfidenceNames = lowConfidenceNames(items, tiers, th.lowConfidenceThreshold());
        if (!lowConfidenceNames.isEmpty()) {
            candidates.add(new Candidate(CODE_LOW_CONFIDENCE, SCOPE_MEAL,
                    lowConfidenceNames.size() + " 项：" + joinNames(lowConfidenceNames)));
        }

        // 7) 正向：只有一条问题都没有时才给
        if (candidates.isEmpty()) {
            candidates.add(new Candidate(CODE_BALANCED, SCOPE_MEAL,
                    "蔬菜、蛋白质、主食均有，未发现明显结构问题"));
        }
        return candidates;
    }

    // ------------------------------------------------------------------
    // 加餐：只判风险标签，不做结构判定
    // ------------------------------------------------------------------
    private List<Candidate> evaluateSnack(List<ItemInput> items, List<String> tiers) {
        List<Candidate> candidates = new ArrayList<>();
        List<String> highNames = namesOfTier(items, tiers, SuitabilityRuleEngine.TIER_HIGH);
        List<String> moderateNames = namesOfTier(items, tiers, SuitabilityRuleEngine.TIER_MODERATE);
        List<String> unknownNames = namesOfTier(items, tiers, SuitabilityRuleEngine.TIER_UNKNOWN);

        if (!highNames.isEmpty()) {
            candidates.add(new Candidate(CODE_SNACK_RISK, SCOPE_SNACK,
                    "高负担成分 " + highNames.size() + " 项：" + joinNames(highNames)));
        } else if (!moderateNames.isEmpty()) {
            candidates.add(new Candidate(CODE_SNACK_RISK, SCOPE_SNACK,
                    "建议适量的成分 " + moderateNames.size() + " 项：" + joinNames(moderateNames)));
        } else if (!items.isEmpty() && unknownNames.size() == items.size()) {
            candidates.add(new Candidate(CODE_INFO_MISSING, SCOPE_SNACK,
                    unknownNames.size() + " 项：" + joinNames(unknownNames)));
        } else {
            candidates.add(new Candidate(CODE_SNACK_OK, SCOPE_SNACK, "未发现明显风险成分"));
        }
        return candidates;
    }

    // ------------------------------------------------------------------
    // 数值聚合
    // ------------------------------------------------------------------
    private record Totals(BigDecimal stapleWeight, BigDecimal stapleCarbs, BigDecimal totalCarbs,
                          boolean hasVeg, boolean hasProtein) {

        /** 主食克重超过上限（克重缺失的项不计入求和，不拿 0 冒充）。 */
        boolean stapleOverWeight(MealStructureThresholds th) {
            return stapleWeight != null && stapleWeight.compareTo(th.stapleWeightMaxG()) > 0;
        }

        /** 主食碳水占整餐碳水 ≥ 上限（整餐碳水为 0/未知时该条件不成立）。 */
        boolean stapleOverRatio(MealStructureThresholds th) {
            if (stapleCarbs == null || totalCarbs == null || totalCarbs.signum() <= 0) {
                return false;
            }
            return stapleCarbs.divide(totalCarbs, 4, RoundingMode.HALF_UP)
                    .compareTo(th.stapleCarbRatioMax()) >= 0;
        }

        BigDecimal stapleCarbPercent() {
            if (stapleCarbs == null || totalCarbs == null || totalCarbs.signum() <= 0) {
                return null;
            }
            return stapleCarbs.multiply(BigDecimal.valueOf(100)).divide(totalCarbs, 0, RoundingMode.HALF_UP);
        }
    }

    private Totals totalsOf(List<ItemInput> items, MealStructureThresholds th) {
        BigDecimal stapleWeight = null;
        BigDecimal stapleCarbs = null;
        BigDecimal totalCarbs = null;
        boolean hasVeg = false;
        boolean hasProtein = false;
        for (ItemInput item : items) {
            if (item == null) {
                continue;
            }
            Integer category = item.getCategoryCode();
            boolean staple = category != null && th.stapleCategories().contains(category);
            if (category != null && th.vegCategories().contains(category)) {
                hasVeg = true;
            }
            if (category != null && th.proteinCategories().contains(category)) {
                hasProtein = true;
            }
            if (item.getCarbsG() != null) {
                totalCarbs = add(totalCarbs, item.getCarbsG());
                if (staple) {
                    stapleCarbs = add(stapleCarbs, item.getCarbsG());
                }
            }
            if (staple && item.getWeightG() != null) {
                stapleWeight = add(stapleWeight, item.getWeightG());
            }
        }
        return new Totals(stapleWeight, stapleCarbs, totalCarbs, hasVeg, hasProtein);
    }

    /** 主食过量依据：把命中的条件都写出来（两个条件都中时前端能看出是「取或」）。 */
    private String stapleDetail(Totals totals, MealStructureThresholds th) {
        List<String> parts = new ArrayList<>();
        if (totals.stapleOverWeight(th)) {
            parts.add("主食合计 " + plain(totals.stapleWeight()) + "g（>" + plain(th.stapleWeightMaxG()) + "g）");
        }
        if (totals.stapleOverRatio(th)) {
            parts.add("主食碳水占整餐 " + plain(totals.stapleCarbPercent()) + "%（≥"
                    + plain(th.stapleCarbRatioMax().multiply(BigDecimal.valueOf(100))) + "%）");
        }
        return String.join("；", parts);
    }

    private static BigDecimal add(BigDecimal base, BigDecimal delta) {
        return base == null ? delta : base.add(delta);
    }

    /** 按档位取食物名；tiers 与 items 同序，越界按 UNKNOWN 处理（不抛错）。 */
    private static List<String> namesOfTier(List<ItemInput> items, List<String> tiers, String tier) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            String itemTier = i < tiers.size() ? tiers.get(i) : SuitabilityRuleEngine.TIER_UNKNOWN;
            if (tier.equals(itemTier) && items.get(i) != null) {
                names.add(itemName(items.get(i), i));
            }
        }
        return names;
    }

    /**
     * 低置信：置信度低于门槛且库已命中。
     * 库未命中的那批已经是 UNKNOWN，由 INFO_MISSING 负责，避免同一批食物出两条建议。
     */
    private static List<String> lowConfidenceNames(List<ItemInput> items, List<String> tiers, int threshold) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            ItemInput item = items.get(i);
            if (item == null || item.getConfidence() == null || item.getConfidence() >= threshold) {
                continue;
            }
            String itemTier = i < tiers.size() ? tiers.get(i) : SuitabilityRuleEngine.TIER_UNKNOWN;
            if (SuitabilityRuleEngine.TIER_UNKNOWN.equals(itemTier)) {
                continue;
            }
            names.add(itemName(item, i));
        }
        return names;
    }

    private static List<String> namesOfTag(List<ItemInput> items, String tagCode) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            ItemInput item = items.get(i);
            if (item != null && item.getTagCodes() != null && item.getTagCodes().contains(tagCode)) {
                names.add(itemName(item, i));
            }
        }
        return names;
    }

    private static String itemName(ItemInput item, int index) {
        String name = item.getFoodName();
        return name == null || name.isBlank() ? "第" + (index + 1) + "项" : name;
    }

    /** 名称拼接：最多展示 3 个，其余用「等 N 项」收尾。 */
    private static String joinNames(List<String> names) {
        if (names.size() <= 3) {
            return String.join("、", names);
        }
        return String.join("、", names.subList(0, 3)) + " 等 " + names.size() + " 项";
    }

    // ------------------------------------------------------------------
    // 候选 → DTO
    // ------------------------------------------------------------------
    /** 待排序的候选；detail 是「依据」用的数据句，lead/action 在输出时按配置解析。 */
    private record Candidate(String code, String scope, String detail) {
        int priority() {
            return PRIORITIES.getOrDefault(code, 999);
        }

        String level() {
            return LEVELS.getOrDefault(code, LEVEL_UNKNOWN);
        }
    }

    private static MealAdvice toAdvice(Candidate candidate, boolean primary,
                                       Map<String, String> texts, String disclaimer) {
        String[] fallback = FALLBACK_TEXTS.getOrDefault(candidate.code(), new String[]{"", ""});
        String lead = textOr(texts, candidate.code(), "lead", fallback[0]);
        String action = textOr(texts, candidate.code(), "action", fallback[1]);

        Map<String, String> values = new LinkedHashMap<>();
        values.put("{itemCount}", countOf(candidate.detail()));
        values.put("{glucose}", glucoseOf(candidate.detail()));

        MealAdvice advice = new MealAdvice();
        advice.setCode(candidate.code());
        advice.setScope(candidate.scope());
        advice.setLevel(candidate.level());
        advice.setLeadText(fill(lead, values));
        advice.setActionText(fill(action, values));
        advice.setReasonText(reasonOf(candidate.detail(), disclaimer));
        advice.setPrimary(primary);
        return advice;
    }

    private static StructureFinding toFinding(Candidate candidate) {
        StructureFinding finding = new StructureFinding();
        finding.setCode(candidate.code());
        finding.setName(NAMES.getOrDefault(candidate.code(), candidate.code()));
        finding.setLevel(candidate.level());
        finding.setDetail(candidate.detail());
        return finding;
    }

    private static String textOr(Map<String, String> texts, String code, String part, String fallback) {
        String key = "struct_" + code.toLowerCase() + "_" + part;
        String value = texts == null ? null : texts.get(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    /** 依据句统一为「依据：…。免责声明」；免责声明每条都带，避免被折叠后看不见。 */
    private static String reasonOf(String detail, String disclaimer) {
        String basis = detail == null || detail.isBlank() ? "" : "依据：" + detail + "。";
        return disclaimer == null || disclaimer.isBlank() ? basis : basis + disclaimer;
    }

    /** 从 detail 里取「N 项」的数量，供文案 {itemCount} 使用；取不到按 1。 */
    private static String countOf(String detail) {
        if (detail != null) {
            Matcher matcher = ITEM_COUNT.matcher(detail);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        return "1";
    }

    /** 从 detail 里取血糖数值，供文案 {glucose} 使用；取不到给空串（文案里只会出现在血糖项）。 */
    private static String glucoseOf(String detail) {
        if (detail != null) {
            Matcher matcher = PRE_MEAL_GLUCOSE.matcher(detail);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        return "";
    }

    private static String fill(String template, Map<String, String> values) {
        if (template == null || template.isEmpty()) {
            return template;
        }
        String result = template;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            result = result.replace(entry.getKey(), entry.getValue());
        }
        return result;
    }

    private static String plain(BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }
}

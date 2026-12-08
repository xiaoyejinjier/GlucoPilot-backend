package com.threadfit.glucopilot.meal.suitability;

import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.ItemInput;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.MealAdvice;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.MealContext;
import com.threadfit.glucopilot.meal.suitability.engine.MealStructureEngine;
import com.threadfit.glucopilot.meal.suitability.engine.MealStructureThresholds;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 整餐结构/情境引擎：锁「取或」判定、优先级排序、1 主 2 次截断、加餐轻量化与免责声明。
 * <p>引擎是纯函数，这里不启动 Spring。
 */
class MealStructureEngineTest {

    private static final String DISCLAIMER = "以上结果为通用参考，不构成医疗建议；具体饮食请遵医嘱。";
    private static final MealStructureEngine ENGINE = new MealStructureEngine();

    @Test
    void stapleOverWhenWeightExceedsLimit() {
        // 克重 260g > 200g（碳水占比仅 40%，不满足第二个条件）
        MealStructureEngine.Result result = evaluate(
                List.of(item("米饭", 1, "260", "52"), item("鸡胸肉", 2, "100", "0"), veg("西兰花")),
                List.of("LOW", "LOW", "LOW"),
                mainMeal(null, null), MealStructureThresholds.defaults());

        assertContains(result, MealStructureEngine.CODE_STAPLE_OVER);
        assertTrue(result.advices().get(0).getReasonText().contains("主食合计 260g"));
    }

    @Test
    void stapleOverWhenCarbRatioReachesLimit() {
        // 克重只有 150g（不超 200g），但主食碳水 65g / 整餐 100g = 65% ≥ 65% → 取或的第二条命中
        MealStructureEngine.Result result = evaluate(
                List.of(item("米饭", 1, "150", "65"), item("鸡胸肉", 2, "120", "0"),
                        item("炒青菜", 3, "150", "10"), item("苹果", 4, "100", "25")),
                List.of("LOW", "LOW", "LOW", "LOW"),
                mainMeal(null, null), MealStructureThresholds.defaults());

        assertContains(result, MealStructureEngine.CODE_STAPLE_OVER);
        assertTrue(result.advices().get(0).getReasonText().contains("主食碳水占整餐 65%"));
    }

    @Test
    void noVegSkippedWhenMealCarbsAreLow() {
        // 整餐碳水只有 8g（<30g）：不提示缺蔬菜，避免「一杯牛奶」被说成结构问题
        MealStructureEngine.Result result = evaluate(
                List.of(item("牛奶", 5, "200", "8")),
                List.of("LOW"), mainMeal(null, null), MealStructureThresholds.defaults());

        assertFalse(hasCode(result, MealStructureEngine.CODE_NO_VEG));
        assertFalse(hasCode(result, MealStructureEngine.CODE_NO_PROTEIN));
    }

    @Test
    void glucoseOutranksStructureAndAdvicesAreCappedAtThree() {
        // 血糖过高 + 主食过量 + 无蔬菜 + 无蛋白：4 条候选只输出 3 条，安全项排第一
        MealStructureEngine.Result result = evaluate(
                List.of(item("米饭", 1, "300", "80")),
                List.of("HIGH"), mainMeal(new BigDecimal("11.2"), 2),
                MealStructureThresholds.defaults());

        List<MealAdvice> advices = result.advices();
        assertEquals(3, advices.size());
        assertEquals(MealStructureEngine.CODE_GLUCOSE_HIGH, advices.get(0).getCode());
        assertEquals("HIGH", advices.get(0).getLevel());
        assertTrue(advices.get(0).getPrimary());
        assertFalse(advices.get(1).getPrimary());
        assertEquals(MealStructureEngine.CODE_STAPLE_OVER, advices.get(1).getCode());
        assertEquals(MealStructureEngine.CODE_NO_VEG, advices.get(2).getCode());
        // 全部候选都进依据（单项 HIGH 与「缺少蛋白质」只不进推荐列表，不是没判定）
        assertEquals(5, result.findings().size());
        assertTrue(advices.get(0).getLeadText().contains("11.2"));
    }

    @Test
    void glucoseThresholdFollowsDiabetesType() {
        Map<String, String> config = Map.of(
                "glucose_premeal_warn_diabetes_2", "7.0",
                "glucose_premeal_warn_diabetes_3", "9.0");
        MealStructureThresholds thresholds = MealStructureThresholds.of(config);
        List<ItemInput> items = List.of(item("米饭", 1, "100", "30"), veg("青菜"));

        // 同一 8.5：二型（7.0）偏高，妊娠（9.0）不触发
        assertContains(evaluate(items, List.of("LOW", "LOW"), mainMeal(new BigDecimal("8.5"), 2), thresholds),
                MealStructureEngine.CODE_GLUCOSE_WARN);
        assertFalse(hasCode(evaluate(items, List.of("LOW", "LOW"), mainMeal(new BigDecimal("8.5"), 3), thresholds),
                MealStructureEngine.CODE_GLUCOSE_WARN));
    }

    @Test
    void snackOnlyJudgesRiskTags() {
        // 加餐：只有一块蛋糕（HIGH），不做主食/蔬菜/蛋白质结构判定
        MealContext snack = new MealContext();
        snack.setMealType(MealStructureEngine.MEAL_TYPE_SNACK);
        MealStructureEngine.Result result = evaluate(
                List.of(item("蛋糕", 10, "80", "40")), List.of("HIGH"), snack,
                MealStructureThresholds.defaults());

        assertEquals(1, result.advices().size());
        assertEquals(MealStructureEngine.CODE_SNACK_RISK, result.advices().get(0).getCode());
        assertEquals("SNACK", result.advices().get(0).getScope());
        assertFalse(hasCode(result, MealStructureEngine.CODE_STAPLE_OVER));
        assertFalse(hasCode(result, MealStructureEngine.CODE_NO_VEG));
        assertFalse(hasCode(result, MealStructureEngine.CODE_NO_PROTEIN));
    }

    @Test
    void balancedOnlyWhenNothingElseTriggers() {
        // 主食 120g/20g 碳水，另有水果分摊碳水 → 两个主食过量条件都不成立
        MealStructureEngine.Result result = evaluate(
                List.of(item("杂粮饭", 1, "120", "20"), item("鸡胸肉", 2, "100", "0"),
                        veg("西兰花"), item("苹果", 4, "150", "30")),
                List.of("LOW", "LOW", "LOW", "LOW"), mainMeal(null, null), MealStructureThresholds.defaults());

        assertEquals(1, result.advices().size());
        assertEquals(MealStructureEngine.CODE_BALANCED, result.advices().get(0).getCode());
        assertEquals("LOW", result.advices().get(0).getLevel());
    }

    @Test
    void everyAdviceCarriesDisclaimerInReason() {
        MealStructureEngine.Result result = evaluate(
                List.of(item("米饭", 1, "300", "80"), item("奶茶", 8, "500", "60")),
                List.of("MODERATE", "HIGH"), mainMeal(new BigDecimal("7.8"), 1),
                MealStructureThresholds.defaults());

        assertFalse(result.advices().isEmpty());
        for (MealAdvice advice : result.advices()) {
            assertTrue(advice.getReasonText().contains("不构成医疗建议"), advice.getCode());
            assertTrue(advice.getReasonText().startsWith("依据："), advice.getCode());
            assertFalse(advice.getLeadText().isBlank());
            assertFalse(advice.getActionText().isBlank());
        }
    }

    // ------------------------------------------------------------------

    private static MealStructureEngine.Result evaluate(List<ItemInput> items, List<String> tiers,
                                                       MealContext context, MealStructureThresholds thresholds) {
        return ENGINE.evaluate(items, tiers, context, thresholds, Map.of(), DISCLAIMER);
    }

    private static MealContext mainMeal(BigDecimal preMeal, Integer diabetesType) {
        MealContext context = new MealContext();
        context.setNodeCode("lunch");
        context.setMealType(MealStructureEngine.MEAL_TYPE_MAIN);
        context.setPreMealGlucose(preMeal);
        context.setDiabetesType(diabetesType);
        return context;
    }

    private static ItemInput item(String name, int category, String weightG, String carbsG) {
        ItemInput item = new ItemInput();
        item.setFoodName(name);
        item.setCategoryCode(category);
        item.setWeightG(new BigDecimal(weightG));
        item.setCarbsG(new BigDecimal(carbsG));
        item.setLibraryStatus("AVAILABLE");
        return item;
    }

    private static ItemInput veg(String name) {
        return item(name, 3, "150", "5");
    }

    private static boolean hasCode(MealStructureEngine.Result result, String code) {
        return result.findings().stream().anyMatch(finding -> code.equals(finding.getCode()));
    }

    private static void assertContains(MealStructureEngine.Result result, String code) {
        assertTrue(hasCode(result, code), "缺少结构项：" + code);
    }
}

package com.threadfit.glucopilot.meal.attribution.engine;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.threadfit.glucopilot.meal.attribution.engine.MealTagAttribution.Attribution;
import static com.threadfit.glucopilot.meal.attribution.engine.MealTagAttribution.LEVEL_CLEAR_RISK;
import static com.threadfit.glucopilot.meal.attribution.engine.MealTagAttribution.LEVEL_INSUFFICIENT;
import static com.threadfit.glucopilot.meal.attribution.engine.MealTagAttribution.LEVEL_NO_CLEAR_RISK;
import static com.threadfit.glucopilot.meal.attribution.engine.MealTagAttribution.evaluate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MealTagAttributionTest {

    @Test
    void emptyInputsAreInsufficient() {
        Attribution result = evaluate(List.of());
        assertEquals(LEVEL_INSUFFICIENT, result.level());
        assertTrue(result.drivers().isEmpty());
    }

    @Test
    void riskTagTriggersClearRiskAndOnlyRiskDriversAreReported() {
        // 米饭命中 REFINED_CARB（风险），豆腐命中 FIBER（非风险）：结论 CLEAR_RISK，驱动只含风险标签
        List<MealTagAttribution.Input> inputs = List.of(
                input("米饭", "REFINED_CARB", true),
                input("豆腐", "FIBER", true));
        Attribution result = evaluate(inputs);
        assertEquals(LEVEL_CLEAR_RISK, result.level());
        assertEquals(1, result.drivers().size());
        assertEquals("REFINED_CARB", result.drivers().get(0).tagCode());
        assertEquals(List.of("米饭"), result.drivers().get(0).foodNames());
    }

    @Test
    void driversFollowPriorityOrderAndDedupeFoodNames() {
        // 两种风险标签同时出现：按 ADDED_SUGAR > FRIED 排序；同名成分只出现一次
        List<MealTagAttribution.Input> inputs = List.of(
                input("炒饭", List.of("FRIED", "ADDED_SUGAR"), true),
                input("米饭", "ADDED_SUGAR", true));
        Attribution result = evaluate(inputs);
        assertEquals(LEVEL_CLEAR_RISK, result.level());
        assertEquals(2, result.drivers().size());
        assertEquals("ADDED_SUGAR", result.drivers().get(0).tagCode());
        assertEquals(List.of("炒饭", "米饭"), result.drivers().get(0).foodNames());
        assertEquals("FRIED", result.drivers().get(1).tagCode());
    }

    @Test
    void noRiskTagWithFullLibraryMatchIsNoClearRisk() {
        List<MealTagAttribution.Input> inputs = List.of(
                input("豆腐", "FIBER", true),
                input("鸡胸", "HIGH_FAT_PROTEIN", true));
        Attribution result = evaluate(inputs);
        assertEquals(LEVEL_NO_CLEAR_RISK, result.level());
        // 非风险标签按 HIGH_FAT_PROTEIN > FIBER 顺序输出
        assertEquals(2, result.drivers().size());
        assertEquals("HIGH_FAT_PROTEIN", result.drivers().get(0).tagCode());
        assertEquals("FIBER", result.drivers().get(1).tagCode());
    }

    @Test
    void unmatchedExceedingHalfIsInsufficient() {
        // 3 项中 2 项未命中库，无风险标签 → 信息不足（保留第三态）
        List<MealTagAttribution.Input> inputs = List.of(
                input("自定义菜", List.of(), false),
                input("家常菜", List.of(), false),
                input("豆腐", "FIBER", true));
        Attribution result = evaluate(inputs);
        assertEquals(LEVEL_INSUFFICIENT, result.level());
        assertTrue(result.drivers().isEmpty());
    }

    @Test
    void unmatchedHalfOrLessWithoutRiskIsNoClearRisk() {
        // 2 项中 1 项未命中库（占比 = 50%），无风险标签 → 信息充分，NO_CLEAR_RISK
        List<MealTagAttribution.Input> inputs = List.of(
                input("自定义菜", List.of(), false),
                input("豆腐", "FIBER", true));
        Attribution result = evaluate(inputs);
        assertEquals(LEVEL_NO_CLEAR_RISK, result.level());
    }

    @Test
    void seasoningOnlyRowsDoNotFabricateRiskDrivers() {
        // 仅配料（葱/姜/蒜）且都没有风险标签：配料不能凭空产生 RISK 驱动，也不应让整餐变成 CLEAR_RISK
        List<MealTagAttribution.Input> inputs = List.of(
                input("葱", List.of(), true),
                input("姜", List.of(), true),
                input("蒜", List.of(), true));
        Attribution result = evaluate(inputs);
        assertEquals(LEVEL_NO_CLEAR_RISK, result.level());
        assertTrue(result.drivers().isEmpty());
    }

    @Test
    void hiddenCarbVirtualRowParticipatesLikeNormalItem() {
        // 隐形碳水虚拟行（如红烧汁的估算）以 ADDED_SUGAR 参与归因，点名到该虚拟行
        // 当前 prompt 尚未产出该行（§8 / §9 已知限制），此用例锁定虚拟行一旦接入时的引擎行为
        List<MealTagAttribution.Input> inputs = List.of(
                input("猪里脊", List.of(), true),
                input("青椒", "FIBER", true),
                input("红烧汁", "ADDED_SUGAR", true));
        Attribution result = evaluate(inputs);
        assertEquals(LEVEL_CLEAR_RISK, result.level());
        assertEquals(1, result.drivers().size());
        assertEquals("ADDED_SUGAR", result.drivers().get(0).tagCode());
        assertEquals(List.of("红烧汁"), result.drivers().get(0).foodNames());
    }

    private static MealTagAttribution.Input input(String foodName, String tagCode, boolean libraryMatched) {
        return new MealTagAttribution.Input(foodName, null, List.of(tagCode), libraryMatched);
    }

    private static MealTagAttribution.Input input(String foodName, List<String> tagCodes, boolean libraryMatched) {
        return new MealTagAttribution.Input(foodName, null, tagCodes, libraryMatched);
    }
}

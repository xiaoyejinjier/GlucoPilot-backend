package com.threadfit.glucopilot.meal.suitability;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.meal.attribution.engine.MealTagAttribution;
import com.threadfit.glucopilot.meal.attribution.service.FoodTagCatalog;
import com.threadfit.glucopilot.meal.service.MealNutritionResolver;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos;
import com.threadfit.glucopilot.meal.suitability.engine.SuitabilityRuleEngine;
import com.threadfit.glucopilot.meal.suitability.entity.FoodSuitabilityRule;
import com.threadfit.glucopilot.meal.suitability.mapper.FoodSuitabilityRuleMapper;
import com.threadfit.glucopilot.meal.suitability.service.SuitabilityConfigService;
import com.threadfit.glucopilot.meal.suitability.service.MealContextResolver;
import com.threadfit.glucopilot.meal.suitability.service.impl.MealSuitabilityServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 预览响应组装层：验证「判定依据 = 返回给前端的明细」与 preview/save 共用文案源。
 * <p>引擎与归一化组件均为纯逻辑，这里用 mock 隔离，只锁响应层回填行为。
 */
@ExtendWith(MockitoExtension.class)
class MealSuitabilityServiceImplTest {

    @Mock private FoodSuitabilityRuleMapper ruleMapper;
    @Mock private MealNutritionResolver nutritionResolver;
    @Mock private SuitabilityConfigService configService;
    /** 情境取数（血糖/档案）在响应层测试里不关心，返回 null 即「正餐、无餐前血糖」。 */
    @Mock private MealContextResolver contextResolver;
    /** 标签字典：这里只验证响应层回填，字典内容用空快照，等价于「没有可归因标签」。 */
    @Mock private FoodTagCatalog foodTagCatalog;
    @InjectMocks private MealSuitabilityServiceImpl service;

    @BeforeEach
    void stubTagCatalog() {
        // lenient：部分用例不触发 preview，避免不必要的桩导致严格模式失败
        lenient().when(foodTagCatalog.load())
                .thenReturn(new FoodTagCatalog.Snapshot(List.of(), Map.of()));
    }

    private static final Map<String, String> CONFIG = Map.of(
            "advice_low", "升糖负担低，可按常量食用",
            "advice_high", "升糖负担高，建议少量或替换",
            "advice_unknown", "缺少 GI 或碳水信息，暂无法判断{foodName}的升糖负担");

    @Test
    void previewExposesNormalizedValues() {
        when(ruleMapper.selectList(any())).thenReturn(List.of(glHighRule(null)));
        when(nutritionResolver.resolve(anyList(), eq(true))).thenReturn(List.of(
                resolvedItem("米饭", "21.55", "45", new BigDecimal("83.2"))));
        when(configService.configMap()).thenReturn(CONFIG);

        MealSuitabilityDtos.PreviewResponse response = service.preview(1L, request(null));

        // 整餐由碳水占比最大项（唯一项）定档；worstRuleCode 字段名保留，语义为驱动结论的规则
        assertEquals("HIGH", response.getTier());
        assertEquals("GL_ITEM_HIGH", response.getWorstRuleCode());
        MealSuitabilityDtos.PreviewItem item = response.getItems().get(0);
        // 关键：返回给前端的明细必须是归一化后的值（库补全），前端据此解释 HIGH 结论
        assertEquals(new BigDecimal("83.2"), item.getGiValue());
        assertEquals("HIGH", item.getTier());
        assertEquals("HIGH", item.getBaseTier());
        assertEquals("GL_ITEM_HIGH", item.getRuleCode());
        // 米饭 per100gGL 偏高 → 重点关注（本身偏高），不改整餐档位
        assertEquals(1, response.getFocusItems().size());
        assertEquals("米饭", response.getFocusItems().get(0).getFoodName());
        assertEquals("INTRINSIC", response.getFocusItems().get(0).getReason());
    }

    @Test
    void attributionMarksMajorityUnresolvedAsInsufficient() {
        // 与餐次详情链路同口径（MealRecordServiceImplTest 用同一组数据）：
        // 3 项里 2 项未命中库 → INSUFFICIENT，同一餐两处归因等级一致
        MealSuitabilityDtos.ItemInput unresolved1 = unresolvedItem("自定义菜");
        MealSuitabilityDtos.ItemInput unresolved2 = unresolvedItem("家常菜");
        MealSuitabilityDtos.ItemInput fiber = resolvedItem("豆腐", null, null, null);
        fiber.setTagCodes(List.of("FIBER"));
        when(ruleMapper.selectList(any())).thenReturn(List.of(glHighRule(null)));
        when(nutritionResolver.resolve(anyList(), eq(true)))
                .thenReturn(List.of(unresolved1, unresolved2, fiber));
        when(configService.configMap()).thenReturn(CONFIG);

        MealSuitabilityDtos.PreviewResponse response = service.preview(1L, request(null));

        assertEquals(MealTagAttribution.LEVEL_INSUFFICIENT, response.getAttribution().getLevel());
        assertTrue(response.getAttribution().getDrivers().isEmpty());
    }

    @Test
    void requestItemsAreResolvedInPreviewMode() {
        MealSuitabilityDtos.PreviewRequest request = request(null);
        when(ruleMapper.selectList(any())).thenReturn(List.of(glHighRule(null)));
        when(nutritionResolver.resolve(anyList(), eq(true))).thenReturn(List.of(
                resolvedItem("米饭", "21.55", "45", new BigDecimal("83.2"))));
        when(configService.configMap()).thenReturn(CONFIG);

        service.preview(1L, request);

        // preview 必须是「客户端值优先」，不能走保存路径的库值覆盖
        org.mockito.Mockito.verify(nutritionResolver).resolve(request.getItems(), true);
    }

    @Test
    void unknownRuleVersionIsStillBizRejected() {
        when(ruleMapper.selectList(any())).thenReturn(List.of(glHighRule(null)));
        MealSuitabilityDtos.PreviewRequest request = request("not-exists");

        BizException ex = assertThrows(BizException.class, () -> service.preview(1L, request));

        assertEquals(ErrorCode.BIZ_REJECTED, ex.getErrorCode());
        assertEquals(40001, ex.getErrorCode().getCode());
    }

    @Test
    void previewFillsRuleAdviceTextWithPlaceholders() {
        when(ruleMapper.selectList(any())).thenReturn(List.of(
                glHighRule("{foodName}每100g升糖负荷偏高，建议少量或替换")));
        when(nutritionResolver.resolve(anyList(), eq(true))).thenReturn(List.of(
                resolvedItem("米饭", "21.55", "45", new BigDecimal("83.2"))));
        when(configService.configMap()).thenReturn(CONFIG);

        MealSuitabilityDtos.PreviewResponse response = service.preview(1L, request(null));

        // 规则配置了文案时优先使用规则文案（{foodName} 已替换）
        assertEquals("米饭每100g升糖负荷偏高，建议少量或替换",
                response.getItems().get(0).getAdviceText());
    }

    @Test
    void adviceFallsBackToTierPoolWhenRuleHasNoText() {
        when(ruleMapper.selectList(any())).thenReturn(List.of(glHighRule(null)));
        when(nutritionResolver.resolve(anyList(), eq(true))).thenReturn(List.of(
                resolvedItem("米饭", "21.55", "45", new BigDecimal("83.2"))));
        when(configService.configMap()).thenReturn(CONFIG);

        MealSuitabilityDtos.PreviewResponse response = service.preview(1L, request(null));

        // 规则未配文案时走配置候选池（与 save 同源），保证前后端文案一致
        assertEquals("升糖负担高，建议少量或替换",
                response.getItems().get(0).getAdviceText());
    }

    @Test
    void unknownTierUsesUnknownAdviceAndMissingFields() {
        // UNRESOLVED：per100gGL 为空 → UNKNOWN，展示缺失字段，走 UNKNOWN 兜底池
        when(ruleMapper.selectList(any())).thenReturn(List.of(glHighRule(null)));
        MealSuitabilityDtos.ItemInput unresolved = resolvedItem("自定义菜", null, "50", null);
        unresolved.setMissingFields(List.of("食品库未匹配", "GI", "每100g碳水"));
        when(nutritionResolver.resolve(anyList(), eq(true))).thenReturn(List.of(unresolved));
        when(configService.configMap()).thenReturn(CONFIG);

        MealSuitabilityDtos.PreviewResponse response = service.preview(1L, request(null));

        MealSuitabilityDtos.PreviewItem item = response.getItems().get(0);
        assertEquals("UNKNOWN", item.getTier());
        assertNull(item.getRuleCode());
        assertEquals(List.of("食品库未匹配", "GI", "每100g碳水"), item.getMissingFields());
        assertEquals("缺少 GI 或碳水信息，暂无法判断自定义菜的升糖负担", item.getAdviceText());
        // 全 UNKNOWN → 整餐 UNKNOWN，无重点关注
        assertEquals("UNKNOWN", response.getTier());
        assertNull(response.getWorstRuleCode());
        assertEquals(0, response.getFocusItems().size());
    }

    @Test
    void bigPortionNoLongerRaisesTierAndFocusTextIsIntrinsicOnly() {
        // 2026-11-27 去份量：碳水 65g 不再把 MODERATE 顶成 HIGH，baseTier 恒等于 tier，
        // 重点关注只剩 INTRINSIC 一种原因；文案由配置提供（不再有「份量」表述）
        when(ruleMapper.selectList(any())).thenReturn(List.of(glModerateRule(), glHighRule(null)));
        when(nutritionResolver.resolve(anyList(), eq(true))).thenReturn(List.of(
                resolvedItem("薯条", "22.5", "65", new BigDecimal("55"))));
        when(configService.configMap()).thenReturn(CONFIG);
        when(configService.focusText(eq(CONFIG), eq("薯条")))
                .thenReturn("重点关注：薯条 升糖负担高，建议换用升糖负担更低的食物");

        MealSuitabilityDtos.PreviewResponse response = service.preview(1L, request(null));

        assertEquals("HIGH", response.getItems().get(0).getTier());
        assertEquals("HIGH", response.getItems().get(0).getBaseTier());
        assertEquals("INTRINSIC", response.getItems().get(0).getFocusReason());
        assertEquals("重点关注：薯条 升糖负担高，建议换用升糖负担更低的食物",
                response.getFocusItems().get(0).getText());
    }

    @Test
    void previewAssemblesStructureAdvicesWithDisclaimer() {
        // 260g 米饭 + 少量青菜：主食克重超 200g → 主结论「主食偏多」；无蛋白质 → 次要提示；
        // 蔬菜已有 → 不得再出「缺少蔬菜」
        when(ruleMapper.selectList(any())).thenReturn(List.of(glHighRule(null)));
        MealSuitabilityDtos.ItemInput rice = resolvedItem("米饭", null, "78", null);
        rice.setCategoryCode(1);
        rice.setWeightG(new BigDecimal("260"));
        MealSuitabilityDtos.ItemInput veg = resolvedItem("青菜", null, "4", null);
        veg.setCategoryCode(3);
        veg.setWeightG(new BigDecimal("100"));
        when(nutritionResolver.resolve(anyList(), eq(true))).thenReturn(List.of(rice, veg));
        when(configService.configMap()).thenReturn(CONFIG);
        MealSuitabilityDtos.MealContext context = new MealSuitabilityDtos.MealContext();
        context.setMealType("MAIN_MEAL");
        when(contextResolver.resolve(any(), any(), any(), any())).thenReturn(context);

        MealSuitabilityDtos.PreviewResponse response = service.preview(1L, request(null));

        assertEquals("STAPLE_OVER", response.getAdvices().get(0).getCode());
        assertTrue(response.getAdvices().get(0).getPrimary());
        assertEquals("NO_PROTEIN", response.getAdvices().get(1).getCode());
        // 依据句必须自带免责声明（折叠后也能看见）
        assertTrue(response.getAdvices().get(0).getReasonText().contains("不构成医疗建议"));
        assertTrue(response.getStructures().stream().noneMatch(f -> "NO_VEG".equals(f.getCode())));
        // 情境字段始终透出（血糖未记录时 preMealGlucose 为 null）
        org.junit.jupiter.api.Assertions.assertNotNull(response.getContext());
        assertNull(response.getContext().getPreMealGlucose());
    }

    private MealSuitabilityDtos.PreviewRequest request(String ruleVersion) {
        MealSuitabilityDtos.ItemInput raw = new MealSuitabilityDtos.ItemInput();
        raw.setFoodName("米饭");
        MealSuitabilityDtos.PreviewRequest request = new MealSuitabilityDtos.PreviewRequest();
        request.setNodeCode("BREAKFAST");
        request.setRuleVersion(ruleVersion);
        request.setItems(List.of(raw));
        return request;
    }

    /** resolver 归一化后的判定输入。 */
    private static MealSuitabilityDtos.ItemInput resolvedItem(String name, String per100gGl,
                                                              String carbsG, BigDecimal gi) {
        MealSuitabilityDtos.ItemInput item = new MealSuitabilityDtos.ItemInput();
        item.setFoodName(name);
        item.setPer100gGl(per100gGl == null ? null : new BigDecimal(per100gGl));
        item.setCarbsG(carbsG == null ? null : new BigDecimal(carbsG));
        item.setGiValue(gi);
        item.setGiSource(gi == null ? null : "CLIENT");
        item.setLibraryStatus("AVAILABLE");
        item.setNutritionSource("LIBRARY");
        return item;
    }

    /** 未命中食品库的判定输入（与详情链路 libraryStatus='UNRESOLVED' 对应）。 */
    private static MealSuitabilityDtos.ItemInput unresolvedItem(String name) {
        MealSuitabilityDtos.ItemInput item = new MealSuitabilityDtos.ItemInput();
        item.setFoodName(name);
        item.setTagCodes(List.of());
        item.setLibraryStatus("UNRESOLVED");
        item.setNutritionSource("UNKNOWN");
        return item;
    }

    private static FoodSuitabilityRule glHighRule(String adviceText) {
        FoodSuitabilityRule rule = new FoodSuitabilityRule();
        rule.setRuleCode("GL_ITEM_HIGH");
        rule.setMetric("GL");
        rule.setScope("ITEM");
        rule.setGlMin(new BigDecimal("20"));
        rule.setTier("HIGH");
        rule.setPriority(30);
        rule.setRuleVersion("2026.11.1");
        rule.setIsEnabled(1);
        rule.setAdviceText(adviceText);
        return rule;
    }

    private static FoodSuitabilityRule glModerateRule() {
        FoodSuitabilityRule rule = new FoodSuitabilityRule();
        rule.setRuleCode("GL_ITEM_MODERATE");
        rule.setMetric("GL");
        rule.setScope("ITEM");
        rule.setGlMin(new BigDecimal("10"));
        rule.setGlMax(new BigDecimal("20"));
        rule.setTier("MODERATE");
        rule.setPriority(10);
        rule.setRuleVersion("2026.11.1");
        rule.setIsEnabled(1);
        return rule;
    }

    private static com.threadfit.glucopilot.meal.suitability.entity.MealPortionAdjustRule portionRule(
            String baseTier, String min, String max, String adjustedTier) {
        com.threadfit.glucopilot.meal.suitability.entity.MealPortionAdjustRule rule =
                new com.threadfit.glucopilot.meal.suitability.entity.MealPortionAdjustRule();
        rule.setBaseTier(baseTier);
        rule.setCarbBucketMin(min == null ? null : new BigDecimal(min));
        rule.setCarbBucketMax(max == null ? null : new BigDecimal(max));
        rule.setAdjustedTier(adjustedTier);
        rule.setPriority(20);
        rule.setIsEnabled(1);
        return rule;
    }
}

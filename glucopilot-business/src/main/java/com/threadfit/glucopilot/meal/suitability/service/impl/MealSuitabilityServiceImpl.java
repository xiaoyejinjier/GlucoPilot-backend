package com.threadfit.glucopilot.meal.suitability.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.meal.attribution.engine.MealTagAttribution;
import com.threadfit.glucopilot.meal.attribution.service.FoodTagCatalog;
import com.threadfit.glucopilot.meal.service.MealNutritionResolver;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos;
import com.threadfit.glucopilot.meal.suitability.engine.AdviceResolver;
import com.threadfit.glucopilot.meal.suitability.engine.MealStructureEngine;
import com.threadfit.glucopilot.meal.suitability.engine.MealStructureThresholds;
import com.threadfit.glucopilot.meal.suitability.engine.SuitabilityRuleEngine;
import com.threadfit.glucopilot.meal.suitability.entity.FoodSuitabilityRule;
import com.threadfit.glucopilot.meal.suitability.mapper.FoodSuitabilityRuleMapper;
import com.threadfit.glucopilot.meal.suitability.service.MealSuitabilityService;
import com.threadfit.glucopilot.meal.suitability.service.MealContextResolver;
import com.threadfit.glucopilot.meal.suitability.service.SuitabilityConfigService;
import com.threadfit.glucopilot.meal.support.MealAnalysisTexts;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 适食分析实现：只读规则/配置表 + 调纯引擎，无写库、无外部调用。
 * <p>规则版本：请求显式指定则校验存在并启用；未指定取表内最新启用版本（按字符串序，约定 YYYY.MM.N）。
 *
 * <p>V94 起：判定主指标为 per100gGL（resolver 归一化时计算）；份量修正与整餐聚合参数取自
 * meal_suitability_config / meal_portion_adjust_rule；单项建议与 save 路径共用
 * {@link AdviceResolver}（不再本地维护兜底建议 map，保证保存前后文案一致）。
 *
 * <p>2026-12-08 起补两层（只影响 preview 响应，不改判定口径）：
 * <ul>
 *   <li>L2 整餐结构（主食过量 / 无蔬菜 / 无蛋白 / 高淀粉蔬菜当菜）与 L3 情境（餐前血糖、加餐）→
 *       {@link MealStructureEngine}，输出 1 主 + 最多 2 条折叠建议；</li>
 *   <li>情境取数（糖尿病类型、当日餐前血糖）→ {@link MealContextResolver}，<b>只读</b>不写库。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class MealSuitabilityServiceImpl implements MealSuitabilityService {

    /** 规则表启用标记 */
    private static final int ENABLED = 1;

    /** 免责声明占位文案：定稿需法务/营养师双签（方案 0.2 第 10 项）。 */
    private static final String DISCLAIMER =
            "以上结果为基于食物分类与营养数据的通用参考，不构成医疗建议；具体饮食请遵医嘱。";

    private final FoodSuitabilityRuleMapper ruleMapper;

    /** 明细归一化（只读 food_nutrition）：preview 先归一化再判定。 */
    private final MealNutritionResolver nutritionResolver;

    /** 配置与份量修正规则（与 save 路径共用同一来源）。 */
    private final SuitabilityConfigService configService;

    /** 引擎无状态、不依赖容器，直接持有可避免新增配置类。 */
    private final SuitabilityRuleEngine engine = new SuitabilityRuleEngine();

    /** 结构/情境引擎（L2+L3）：与单项引擎同一套纯函数约定。 */
    private final MealStructureEngine structureEngine = new MealStructureEngine();

    /** 情境取数（糖尿病类型 / 餐前血糖）：只读，不写库。 */
    private final MealContextResolver contextResolver;

    /** 标签字典只读视图：预览里的标签名与归因档位都以 food_tag 为准。 */
    private final FoodTagCatalog foodTagCatalog;

    @Override
    public MealSuitabilityDtos.PreviewResponse preview(Long userId, MealSuitabilityDtos.PreviewRequest request) {
        // userId 本期不参与判定：鉴权已在 Controller 强制，保留入参以固定服务契约（阶段 2 用于快照归属）
        List<FoodSuitabilityRule> enabledRules = ruleMapper.selectList(
                Wrappers.<FoodSuitabilityRule>lambdaQuery().eq(FoodSuitabilityRule::getIsEnabled, ENABLED));

        String ruleVersion = resolveRuleVersion(request.getRuleVersion(), enabledRules);
        List<FoodSuitabilityRule> rules = enabledRules.stream()
                .filter(rule -> ruleVersion.equals(rule.getRuleVersion()))
                .toList();

        // preview 路径客户端值优先：只补客户端没给的字段，不覆盖已给值（否则回归用例 2 的 giValue=75 会被库值顶掉）
        List<MealSuitabilityDtos.ItemInput> items = nutritionResolver.resolve(request.getItems(), true);

        Map<String, String> config = configService.configMap();
        MealStructureThresholds thresholds = MealStructureThresholds.of(config);
        // 餐前血糖按「当天该餐次对应的餐前节点」取；preview 没有记录日字段，用服务端当天
        MealSuitabilityDtos.MealContext context =
                contextResolver.resolve(userId, request.getNodeCode(), LocalDate.now(), thresholds);
        MealSuitabilityDtos.Evaluation evaluation = engine.evaluate(rules, items);
        return toResponse(evaluation, items, ruleVersion, rules, config, thresholds, context);
    }

    /**
     * 校验请求版本可用；未指定时取最新启用版本。
     * <p>该版本<b>存在但规则已全部停用</b>（如 V123 停用 {@code 2026.11.1} 的 GL 规则）时回退到最新启用版本，
     * 不抛错——历史餐次回看会带旧版本号，不能因此打不开。版本根本不存在（客户端笔误）仍按非法参数拒绝，
     * 避免静默吞掉契约错误。
     */
    private String resolveRuleVersion(String requestedVersion, List<FoodSuitabilityRule> enabledRules) {
        // 注意：版本号按字符串序取最大，依赖「YYYY.MM.N 且月/序号不省略前导位」的既有约定。
        // 若将来出现 2026.9.1 这类缺位的版本号，字符串序会把它排在 2026.10.1 之后而被忽略，
        // 届时需改排序键（见方案 §11.8 A-2，第二阶段处理），本轮不动。
        String latest = enabledRules.stream()
                .map(FoodSuitabilityRule::getRuleVersion)
                .max(String::compareTo)
                .orElseThrow(() -> new BizException(ErrorCode.BIZ_REJECTED, "暂无启用的适食规则"));
        if (requestedVersion == null || requestedVersion.isBlank()) {
            return latest;
        }
        boolean enabled = enabledRules.stream()
                .anyMatch(rule -> requestedVersion.equals(rule.getRuleVersion()));
        if (enabled) {
            return requestedVersion;
        }
        Long exists = ruleMapper.selectCount(
                Wrappers.<FoodSuitabilityRule>lambdaQuery()
                        .eq(FoodSuitabilityRule::getRuleVersion, requestedVersion));
        if (exists != null && exists > 0) {
            return latest;
        }
        throw new BizException(ErrorCode.BIZ_REJECTED, "规则版本不存在：" + requestedVersion);
    }

    /**
     * 组装响应：把归一化后的明细回填到判定结果上，前端看到的就是判定实际依据。
     * <p>建议文案走 {@link AdviceResolver}（与 save 共用）；重点关注文案取配置表。
     */
    private MealSuitabilityDtos.PreviewResponse toResponse(MealSuitabilityDtos.Evaluation evaluation,
                                                           List<MealSuitabilityDtos.ItemInput> normalizedItems,
                                                           String ruleVersion,
                                                           List<FoodSuitabilityRule> rules,
                                                           Map<String, String> config,
                                                           MealStructureThresholds thresholds,
                                                           MealSuitabilityDtos.MealContext context) {
        Map<String, FoodSuitabilityRule> ruleByCode = rules.stream()
                .filter(rule -> rule.getRuleCode() != null)
                .collect(Collectors.toMap(FoodSuitabilityRule::getRuleCode, Function.identity(), (a, b) -> a));

        MealSuitabilityDtos.PreviewResponse response = new MealSuitabilityDtos.PreviewResponse();
        // 字典只读一次：标签名与归因档位都取自同一快照，避免同一响应里名称不一致。
        FoodTagCatalog.Snapshot tagSnapshot = foodTagCatalog.load();
        response.setTier(evaluation.getOverallTier());
        response.setTierLabel(MealAnalysisTexts.labelOf(evaluation.getOverallTier()));
        response.setRuleVersion(ruleVersion);
        response.setWorstRuleCode(evaluation.getWorstRuleCode());
        response.setFocusItems(focusItemsOf(evaluation, config));

        List<MealSuitabilityDtos.PreviewItem> previewItems = new ArrayList<>(evaluation.getItems().size());
        for (int i = 0; i < evaluation.getItems().size(); i++) {
            MealSuitabilityDtos.ItemResult result = evaluation.getItems().get(i);
            MealSuitabilityDtos.ItemInput normalized = i < normalizedItems.size() ? normalizedItems.get(i) : null;
            if (normalized != null) {
                result.setCategoryCode(normalized.getCategoryCode());
                result.setGiValue(normalized.getGiValue());
                result.setCarbsG(normalized.getCarbsG());
                result.setLibraryStatus(normalized.getLibraryStatus());
                result.setNutritionSource(normalized.getNutritionSource());
                result.setTagCodes(normalized.getTagCodes());
            }
            FoodSuitabilityRule hit = result.getRuleCode() == null ? null : ruleByCode.get(result.getRuleCode());

            MealSuitabilityDtos.PreviewItem item = new MealSuitabilityDtos.PreviewItem();
            item.setFoodId(result.getFoodId());
            item.setFoodName(result.getFoodName());
            item.setTier(result.getTier());
            item.setTierLabel(MealAnalysisTexts.labelOf(result.getTier()));
            item.setBaseTier(result.getBaseTier());
            item.setAdviceText(AdviceResolver.resolve(hit, result.getTier(), normalized, i, config));
            item.setRuleCode(result.getRuleCode());
            item.setPer100gGl(result.getPer100gGl());
            item.setGiSource(result.getGiSource());
            item.setGiReliability(result.getGiReliability());
            item.setMissingFields(result.getMissingFields());
            item.setFocused(result.getFocused());
            item.setFocusReason(result.getFocusReason());
            item.setCategoryCode(result.getCategoryCode());
            item.setGiValue(result.getGiValue());
            item.setCarbsG(result.getCarbsG());
            item.setLibraryStatus(result.getLibraryStatus());
            item.setNutritionSource(result.getNutritionSource());
            item.setTagCodes(result.getTagCodes());
            item.setTagLabels(tagSnapshot.labelsOf(result.getTagCodes()));
            previewItems.add(item);
        }
        response.setItems(previewItems);
        response.setAttribution(buildAttribution(normalizedItems, tagSnapshot.profile()));
        response.setDisclaimer(DISCLAIMER);
        // 结构/情境建议：单项档位直接复用引擎输出，保证「建议」与「明细」同源
        List<String> tiers = evaluation.getItems().stream().map(MealSuitabilityDtos.ItemResult::getTier).toList();
        MealStructureEngine.Result structure =
                structureEngine.evaluate(normalizedItems, tiers, context, thresholds, config, DISCLAIMER);
        response.setAdvices(structure.advices());
        response.setStructures(structure.findings());
        response.setContext(context);
        return response;
    }

    /** 归因（attribution）：与 tier 并存，只服务统计页，不覆盖适食结论。 */
    private MealSuitabilityDtos.Attribution buildAttribution(List<MealSuitabilityDtos.ItemInput> items,
                                                             MealTagAttribution.TagProfile profile) {
        List<MealTagAttribution.Input> inputs = items.stream()
                .map(item -> new MealTagAttribution.Input(
                        item.getFoodName(),
                        item.getDishName(),
                        item.getTagCodes(),
                        // 与详情链路同一口径（契约文档同式）：既要求打过标签快照，又要求库已命中
                        item.getTagCodes() != null && !"UNRESOLVED".equals(item.getLibraryStatus())))
                .toList();
        MealTagAttribution.Attribution result = MealTagAttribution.evaluate(inputs, profile);

        MealSuitabilityDtos.Attribution dto = new MealSuitabilityDtos.Attribution();
        dto.setLevel(result.level());
        dto.setCopyKey(result.copyKey());
        dto.setDrivers(result.drivers().stream().map(driver -> {
            MealSuitabilityDtos.AttributionDriver d = new MealSuitabilityDtos.AttributionDriver();
            d.setTagCode(driver.tagCode());
            d.setTagName(driver.tagName());
            d.setFoodNames(driver.foodNames());
            d.setCopyText(driver.copyText());
            return d;
        }).toList());
        return dto;
    }

    private List<MealSuitabilityDtos.FocusItem> focusItemsOf(MealSuitabilityDtos.Evaluation evaluation,
                                                             Map<String, String> config) {
        List<MealSuitabilityDtos.FocusItem> focusItems = new ArrayList<>();
        for (MealSuitabilityDtos.FocusItem focus : evaluation.getFocusItems()) {
            focus.setText(configService.focusText(config, focus.getFoodName()));
            focusItems.add(focus);
        }
        return focusItems;
    }
}

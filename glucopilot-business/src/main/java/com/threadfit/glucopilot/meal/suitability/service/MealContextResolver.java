package com.threadfit.glucopilot.meal.suitability.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.threadfit.glucopilot.common.constant.GlucoseNodes;
import com.threadfit.glucopilot.glucose.entity.GlucoseRecord;
import com.threadfit.glucopilot.glucose.mapper.GlucoseRecordMapper;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.MealContext;
import com.threadfit.glucopilot.meal.suitability.engine.MealStructureEngine;
import com.threadfit.glucopilot.meal.suitability.engine.MealStructureThresholds;
import com.threadfit.glucopilot.profile.health.entity.UserHealth;
import com.threadfit.glucopilot.profile.health.mapper.UserHealthMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

/**
 * 判定情境解析：餐次类型 + 餐前血糖 + 糖尿病类型（只读）。
 *
 * <h2>为什么单独一个类</h2>
 * preview 的「不写库」是硬约束：健康档案读取刻意<b>不走</b> {@code HealthProfileService.healthViewOf}
 * （那条路径在档案缺行时会兜底新建一行），这里直接用 mapper 只读查询。
 *
 * <h2>餐前血糖取数口径</h2>
 * 只取<b>同一记录日、该餐次对应的餐前节点</b>（早/午/晚餐前），当日未记录就是 {@code null}。
 * 不拿「最近一次血糖」或前一天的记录凑：餐前血糖的价值就在于「这一餐之前」，
 * 隔了时间或换了餐次的值会给出错误的安全感/危险感。
 *
 * <h2>餐次类型</h2>
 * {@code breakfast/lunch/dinner} 视为正餐做结构判定；其他节点（含缺省、加餐类节点）
 * 视为加餐，只判风险标签。
 */
@Component
@RequiredArgsConstructor
public class MealContextResolver {

    private static final Map<String, String> BEFORE_MEAL_NODES = Map.of(
            GlucoseNodes.BREAKFAST, GlucoseNodes.BEFORE_BREAKFAST,
            GlucoseNodes.LUNCH, GlucoseNodes.BEFORE_LUNCH,
            GlucoseNodes.DINNER, GlucoseNodes.BEFORE_DINNER);

    private final UserHealthMapper healthMapper;
    private final GlucoseRecordMapper glucoseRecordMapper;

    /**
     * @param nodeCode   请求的餐点节点（可为 null，按正餐处理）
     * @param recordDate 记录日；preview 传服务端当天
     * @param thresholds 血糖阈值来源（按 diabetesType 取值）
     */
    public MealContext resolve(Long userId, String nodeCode, LocalDate recordDate,
                               MealStructureThresholds thresholds) {
        MealStructureThresholds th = thresholds == null ? MealStructureThresholds.defaults() : thresholds;

        Integer diabetesType = diabetesTypeOf(userId);
        int type = MealStructureThresholds.normalizeType(diabetesType);

        MealContext context = new MealContext();
        context.setNodeCode(nodeCode);
        context.setDiabetesType(diabetesType);
        context.setMealType(nodeCode == null || GlucoseNodes.isMealNode(nodeCode)
                ? MealStructureEngine.MEAL_TYPE_MAIN
                : MealStructureEngine.MEAL_TYPE_SNACK);
        context.setPreMealGlucose(preMealGlucose(userId, nodeCode, recordDate));
        context.setGlucoseWarnThreshold(th.glucoseWarn(type));
        context.setGlucoseHighThreshold(th.glucoseHigh(type));
        context.setGlucoseThresholdPendingReview(th.glucoseThresholdPendingReview());
        return context;
    }

    /** 健康档案只读；无档案视为「未填(0)」，不建行。 */
    private Integer diabetesTypeOf(Long userId) {
        if (userId == null) {
            return null;
        }
        UserHealth health = healthMapper.selectOne(new LambdaQueryWrapper<UserHealth>()
                .eq(UserHealth::getUserId, userId)
                .last("LIMIT 1"));
        return health == null ? null : health.getDiabetesType();
    }

    /** 同日晚餐前节点血糖；非正餐节点（加餐）或未记录返回 null。 */
    private BigDecimal preMealGlucose(Long userId, String nodeCode, LocalDate recordDate) {
        // 先挡 null 再查表：Map.of(...) 的 get(null) 会直接抛 NPE（不可变集合不允许 null 键）
        if (userId == null || recordDate == null || nodeCode == null) {
            return null;
        }
        String beforeNode = BEFORE_MEAL_NODES.get(nodeCode);
        if (beforeNode == null) {
            return null;
        }
        GlucoseRecord record = glucoseRecordMapper.selectOne(new LambdaQueryWrapper<GlucoseRecord>()
                .eq(GlucoseRecord::getUserId, userId)
                .eq(GlucoseRecord::getRecordDate, recordDate)
                .eq(GlucoseRecord::getNodeCode, beforeNode)
                .last("LIMIT 1"));
        return record == null ? null : record.getGlucoseValue();
    }
}

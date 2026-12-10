package com.threadfit.glucopilot.consultation.service;

import com.threadfit.glucopilot.ai.business.consultsum.ConsultSummaryPort;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryInput;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryResult;
import com.threadfit.glucopilot.ai.tool.support.GlucoseRates;
import com.threadfit.glucopilot.common.util.JsonUtils;
import com.threadfit.glucopilot.consultation.entity.ConsultationReport;
import com.threadfit.glucopilot.consultation.entity.ConsultationRow;
import com.threadfit.glucopilot.consultation.entity.ConsultationSummary;
import com.threadfit.glucopilot.consultation.mapper.ConsultationMapper;
import com.threadfit.glucopilot.consultation.mapper.ConsultationSummaryMapper;
import com.threadfit.glucopilot.glucose.entity.GlucoseNode;
import com.threadfit.glucopilot.glucose.entity.GlucoseRecord;
import com.threadfit.glucopilot.glucose.period.service.GlucosePeriodService;
import com.threadfit.glucopilot.glucose.record.service.GlucoseRecordService;
import com.threadfit.glucopilot.profile.health.entity.UserHealthChange;
import com.threadfit.glucopilot.profile.health.mapper.UserHealthChangeMapper;
import com.threadfit.glucopilot.profile.health.service.HealthProfileService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * {@link ConsultSummaryPort} 的问诊侧实现：把 AI 侧要读/要写的对象翻译成问诊表与
 * {@code consultation_summary} 表的读写。
 *
 * <p>它活在问诊模块里（有权 import {@code ConsultationMapper} 等业务类），ai 包只面向端口接口——
 * 这就是「ai 永不依赖问诊模块」的落点：依赖方向是 问诊 → ai，反方向只有接口。</p>
 *
 * <h2>报告哈希与幂等</h2>
 * 哈希取「评估 + 用药建议 + 随访建议」三段的 SHA-256，报告内容一变哈希就变，{@code insertPending}
 * 会把它更新进行里——后续「打开详情发现哈希不一致就重生成」的兜底以此为准。
 *
 * <h2>同期健康数据快照（dataSnapshotJson）</h2>
 * 摘要输入除「问诊单 + 医生报告」外，还拼一块「同期健康数据」快照，让摘要"有数"：
 * <ul>
 *   <li><b>血糖聚合</b>：按问诊主题定窗口（GLUCOSE 14 天 / MEDICATION 30 天 / 其余 7 天），
 *       用 {@link GlucoseRates} 与 {@link GlucoseRecordService#listRange} 算「测量天数、条数、
 *       均值、达标率、低血糖次数、高血糖次数」；目标值来自健康档案，没有档案就回落通用值。</li>
 *   <li><b>用药聚合</b>：口径是「当前用药（{@code user_health.medication}）+ 窗口内变更
 *       （{@code user_health_change}）+ 本次调整（报告用药建议）」。项目里<b>没有逐次服药记录</b>，
 *       所以只能取这三样，不能编出「7 天服了 21 次药」。</li>
 * </ul>
 * 快照聚合<b>尽力而为</b>：任何一块取数失败只降级成空，绝不因此让摘要生成整体失败。
 */
@Slf4j
@Component
public class ConsultSummaryPortImpl implements ConsultSummaryPort {

    /** 用药变更审计最多取这么多条，防止窗口内异常多。 */
    private static final int MAX_MEDICATION_CHANGES = 20;

    private static final String EMPTY_SNAPSHOT = "{}";

    private final ConsultationMapper consultationMapper;

    private final ConsultationSummaryMapper summaryMapper;

    private final GlucoseRecordService glucoseRecordService;

    private final GlucosePeriodService glucosePeriodService;

    private final HealthProfileService healthProfileService;

    private final UserHealthChangeMapper userHealthChangeMapper;

    private final JsonUtils jsonUtils;

    public ConsultSummaryPortImpl(
            ConsultationMapper consultationMapper,
            ConsultationSummaryMapper summaryMapper,
            GlucoseRecordService glucoseRecordService,
            GlucosePeriodService glucosePeriodService,
            HealthProfileService healthProfileService,
            UserHealthChangeMapper userHealthChangeMapper,
            JsonUtils jsonUtils) {
        this.consultationMapper = consultationMapper;
        this.summaryMapper = summaryMapper;
        this.glucoseRecordService = glucoseRecordService;
        this.glucosePeriodService = glucosePeriodService;
        this.healthProfileService = healthProfileService;
        this.userHealthChangeMapper = userHealthChangeMapper;
        this.jsonUtils = jsonUtils;
    }

    @Override
    public ConsultSummaryInput load(long consultationId) {
        ConsultationRow row = consultationMapper.find(consultationId);
        if (row == null) {
            return null;
        }
        ConsultationReport report = consultationMapper.report(consultationId);
        if (report == null) {
            return null;
        }
        String topic = row.getTopicName() != null && !row.getTopicName().isBlank()
                ? row.getTopicName()
                : (row.getTopic() == null ? "" : row.getTopic());
        return new ConsultSummaryInput(
                consultationId, topic, buildReportText(report), hashOf(report), buildSnapshot(row, report));
    }

    @Override
    public boolean isPending(long consultationId) {
        ConsultationSummary summary = summaryMapper.selectByConsultationId(consultationId);
        return summary != null && "PENDING".equals(summary.getStatus());
    }

    @Override
    public boolean isReady(long consultationId) {
        ConsultationSummary summary = summaryMapper.selectByConsultationId(consultationId);
        return summary != null && "READY".equals(summary.getStatus());
    }

    @Override
    public void requestPending(long consultationId) {
        ConsultationReport report = consultationMapper.report(consultationId);
        if (report == null) {
            return;
        }
        ConsultationSummary summary = new ConsultationSummary();
        summary.setConsultationId(consultationId);
        summary.setDoctorReportHash(hashOf(report));
        summaryMapper.insertPending(summary);
    }

    @Override
    public void markReady(long consultationId, ConsultSummaryResult result, String modelCode, String promptVersion,
            String dataSnapshotJson) {
        ConsultationSummary summary = new ConsultationSummary();
        summary.setConsultationId(consultationId);
        summary.setChiefComplaint(result.chiefComplaint());
        summary.setAssessmentDigest(result.assessmentDigest());
        summary.setMedicationActionsJson(result.medicationActionsJson());
        summary.setLifestyleActionsJson(result.lifestyleActionsJson());
        summary.setFollowUp(result.followUp());
        summary.setRedFlagsJson(result.redFlagsJson());
        summary.setSummaryText(result.summaryText());
        summary.setAiModel(modelCode == null ? "" : modelCode);
        summary.setAiPromptVer(promptVersion == null ? "" : promptVersion);
        summary.setDataSnapshotJson(dataSnapshotJson == null ? EMPTY_SNAPSHOT : dataSnapshotJson);
        summaryMapper.markReady(summary);
    }

    @Override
    public void markFailed(long consultationId, String reason) {
        summaryMapper.markFailed(consultationId, reason);
    }

    /** 把报告三段拼成带标签的正文；空白段落整段跳过。 */
    private String buildReportText(ConsultationReport report) {
        StringBuilder sb = new StringBuilder();
        append(sb, "医生评估", report.getAssessment());
        append(sb, "用药建议", report.getMedicationAdvice());
        append(sb, "随访建议", report.getFollowUpAdvice());
        return sb.toString().trim();
    }

    private void append(StringBuilder sb, String label, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append("\n\n");
        }
        sb.append("【").append(label).append("】\n").append(value.trim());
    }

    /** 报告三段原文的 SHA-256（小写 hex）；与 {@link #buildReportText} 不同，这里用原文不分标签。 */
    private String hashOf(ConsultationReport report) {
        String raw = nvl(report.getAssessment()) + "\n" + nvl(report.getMedicationAdvice()) + "\n"
                + nvl(report.getFollowUpAdvice());
        return sha256(raw);
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    /** 组装同期健康数据快照 JSON；任何一块取数失败只降级，不抛出。 */
    private String buildSnapshot(ConsultationRow row, ConsultationReport report) {
        int windowDays = windowDaysOf(row.getTopic());
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("windowDays", windowDays);
        snapshot.put("glucose", glucoseBlock(row.getPatientId(), windowDays));
        snapshot.put("medication", medicationBlock(row.getPatientId(), report, windowDays));
        try {
            return jsonUtils.toJson(snapshot);
        } catch (RuntimeException ex) {
            log.warn("问诊摘要：快照序列化失败（降级为空快照） consultationId={}", row.getId(), ex);
            return EMPTY_SNAPSHOT;
        }
    }

    /** 血糖窗口随问诊主题走：GLUCOSE 14 天、MEDICATION 30 天、其余 7 天（与已定口径一致）。 */
    private int windowDaysOf(String topic) {
        if ("GLUCOSE".equalsIgnoreCase(topic)) {
            return 14;
        }
        if ("MEDICATION".equalsIgnoreCase(topic)) {
            return 30;
        }
        return 7;
    }

    /** 血糖聚合块；取数失败返回空 map（摘要照常生成，只是这一块"没数"）。 */
    private Map<String, Object> glucoseBlock(long userId, int windowDays) {
        Map<String, Object> block = new LinkedHashMap<>();
        try {
            LocalDate today = LocalDate.now();
            LocalDate from = today.minusDays(windowDays - 1L);
            List<GlucoseRecord> rows = glucoseRecordService.listRange(userId, from, today);
            List<BigDecimal> values = rows.stream().map(GlucoseRecord::getGlucoseValue).toList();
            Map<String, GlucoseNode> nodes = glucosePeriodService.nodeMap();
            List<Boolean> meals = rows.stream()
                    .map(r -> GlucosePeriodService.isMeal(nodes.get(r.getNodeCode())))
                    .toList();
            GlucoseRates.Targets targets = GlucoseRates.targets(healthProfileService.healthViewOf(userId));
            GlucoseRates.Tally tally = GlucoseRates.tally(values, meals, targets);
            long measureDays = rows.stream()
                    .map(GlucoseRecord::getRecordDate)
                    .filter(Objects::nonNull)
                    .distinct()
                    .count();
            block.put("measureDays", measureDays);
            block.put("recordCount", tally.total());
            block.put("avg", GlucoseRates.mean(values));
            block.put("inRangeRate", tally.inRangeRate());
            block.put("lowCount", tally.low());
            block.put("highCount", tally.high());
            block.put("targetsFromProfile", targets.fromProfile());
        } catch (RuntimeException ex) {
            log.warn("问诊摘要：血糖快照聚合失败（降级为空快照） userId={}", userId, ex);
        }
        return block;
    }

    /** 用药聚合块：当前用药 + 窗口内变更 + 本次调整；取数失败分别降级。 */
    private Map<String, Object> medicationBlock(long userId, ConsultationReport report, int windowDays) {
        Map<String, Object> block = new LinkedHashMap<>();
        String current = "";
        try {
            var view = healthProfileService.healthViewOf(userId);
            current = view == null || view.getMedication() == null ? "" : view.getMedication();
        } catch (RuntimeException ex) {
            log.warn("问诊摘要：当前用药读取失败（降级为空） userId={}", userId, ex);
        }
        List<Map<String, Object>> changes = new ArrayList<>();
        try {
            LocalDateTime since = LocalDateTime.now().minusDays(windowDays);
            List<UserHealthChange> rows =
                    userHealthChangeMapper.selectFieldChanges(userId, "medication", since, MAX_MEDICATION_CHANGES);
            for (UserHealthChange c : rows) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("at", c.getGmtCreate() == null ? null : c.getGmtCreate().toString());
                item.put("from", c.getOldValue() == null ? "" : c.getOldValue());
                item.put("to", c.getNewValue() == null ? "" : c.getNewValue());
                item.put("source", c.getChangeSource() == null ? "" : c.getChangeSource());
                changes.add(item);
            }
        } catch (RuntimeException ex) {
            log.warn("问诊摘要：用药变更审计读取失败（降级为空） userId={}", userId, ex);
        }
        block.put("current", current);
        block.put("changes", changes);
        block.put("thisAdjustment",
                report.getMedicationAdvice() == null ? "" : report.getMedicationAdvice().trim());
        return block;
    }
}

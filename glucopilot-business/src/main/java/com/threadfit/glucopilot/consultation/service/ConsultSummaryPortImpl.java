package com.threadfit.glucopilot.consultation.service;

import com.threadfit.glucopilot.ai.business.consultsum.ConsultSummaryPort;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryInput;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryResult;
import com.threadfit.glucopilot.consultation.entity.ConsultationReport;
import com.threadfit.glucopilot.consultation.entity.ConsultationRow;
import com.threadfit.glucopilot.consultation.entity.ConsultationSummary;
import com.threadfit.glucopilot.consultation.mapper.ConsultationMapper;
import com.threadfit.glucopilot.consultation.mapper.ConsultationSummaryMapper;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * {@link ConsultSummaryPort} 的问诊侧实现：把 AI 侧要读/要写的对象翻译成问诊表与
 * {@code consultation_summary} 表的读写。
 *
 * <p>它活在问诊模块里（有权 import {@code ConsultationMapper}），ai 包只面向端口接口——
 * 这就是「ai 永不依赖问诊模块」的落点：依赖方向是 问诊 → ai，反方向只有接口。</p>
 *
 * <h2>报告哈希与幂等</h2>
 * 哈希取「评估 + 用药建议 + 随访建议」三段的 SHA-256，报告内容一变哈希就变，{@code insertPending}
 * 会把它更新进行里——后续「打开详情发现哈希不一致就重生成」的兜底以此为准。
 */
@Component
public class ConsultSummaryPortImpl implements ConsultSummaryPort {

    private final ConsultationMapper consultationMapper;

    private final ConsultationSummaryMapper summaryMapper;

    public ConsultSummaryPortImpl(ConsultationMapper consultationMapper,
            ConsultationSummaryMapper summaryMapper) {
        this.consultationMapper = consultationMapper;
        this.summaryMapper = summaryMapper;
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
        // TODO(批5)：这里要接「同期健康数据聚合」（近期血糖 + 当前用药），当前先给空快照
        return new ConsultSummaryInput(consultationId, topic, buildReportText(report), hashOf(report), "{}");
    }

    @Override
    public boolean isPending(long consultationId) {
        ConsultationSummary summary = summaryMapper.selectByConsultationId(consultationId);
        return summary != null && "PENDING".equals(summary.getStatus());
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
        summary.setDataSnapshotJson(dataSnapshotJson == null ? "{}" : dataSnapshotJson);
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
        String raw = nvl(report.getAssessment()) + "\n" + nvl(report.getMedicationAdvice()) + "\n" + nvl(report.getFollowUpAdvice());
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
}

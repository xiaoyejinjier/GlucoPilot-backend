package com.threadfit.glucopilot.consultation.service;

import com.threadfit.glucopilot.ai.tool.port.ConsultationSummaryQuery;
import com.threadfit.glucopilot.consultation.entity.ConsultationRow;
import com.threadfit.glucopilot.consultation.entity.ConsultationSummary;
import com.threadfit.glucopilot.consultation.mapper.ConsultationMapper;
import com.threadfit.glucopilot.consultation.mapper.ConsultationSummaryMapper;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link ConsultationSummaryQuery} 的问诊侧实现：把 AI 只读工具的「查我的问诊摘要」翻译成
 * 摘要表 + 问诊单的读。归属校验靠 {@link ConsultationSummaryMapper#selectRecentByPatient} 的
 * JOIN（只回 {@code consultation_request.patient_id = viewer} 的行），这里只负责把主题名补全。
 */
@Component
public class ConsultationSummaryQueryImpl implements ConsultationSummaryQuery {

    private final ConsultationSummaryMapper summaryMapper;

    private final ConsultationMapper consultationMapper;

    public ConsultationSummaryQueryImpl(
            ConsultationSummaryMapper summaryMapper, ConsultationMapper consultationMapper) {
        this.summaryMapper = summaryMapper;
        this.consultationMapper = consultationMapper;
    }

    @Override
    public List<Item> list(long viewer, int limit) {
        int capped = Math.min(Math.max(limit, 1), 10);
        List<ConsultationSummary> rows = summaryMapper.selectRecentByPatient(viewer, capped);
        List<Item> items = new ArrayList<>(rows.size());
        for (ConsultationSummary s : rows) {
            items.add(toItem(s));
        }
        return items;
    }

    /** 摘要行 → 给模型的视图；主题名从问诊单补全（没有就退回主题编码）。 */
    private Item toItem(ConsultationSummary s) {
        String topic = "";
        ConsultationRow row = consultationMapper.find(s.getConsultationId());
        if (row != null) {
            topic = row.getTopicName() != null && !row.getTopicName().isBlank()
                    ? row.getTopicName()
                    : (row.getTopic() == null ? "" : row.getTopic());
        }
        return new Item(
                s.getConsultationId(),
                topic,
                s.getChiefComplaint() == null ? "" : s.getChiefComplaint(),
                s.getSummaryText() == null ? "" : s.getSummaryText(),
                s.getUpdatedAt() == null ? null : s.getUpdatedAt().toString());
    }
}

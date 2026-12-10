package com.threadfit.glucopilot.consultation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.threadfit.glucopilot.ai.tool.port.ConsultationSummaryQuery;
import com.threadfit.glucopilot.consultation.entity.ConsultationRow;
import com.threadfit.glucopilot.consultation.entity.ConsultationSummary;
import com.threadfit.glucopilot.consultation.mapper.ConsultationMapper;
import com.threadfit.glucopilot.consultation.mapper.ConsultationSummaryMapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

/**
 * {@link ConsultationSummaryQueryImpl} 的单元测试：只守「归属、顺序、主题名补全、条数夹紧」
 * 这四件事。真正的归属过滤在 SQL 的 JOIN 里（{@code consultation_request.patient_id = viewer}），
 * 这里用 Mockito 模拟那一层，验证 Java 侧的翻译对不对。
 */
@ExtendWith(MockitoExtension.class)
class ConsultationSummaryQueryImplTest {

    @Mock
    private ConsultationSummaryMapper summaryMapper;

    @Mock
    private ConsultationMapper consultationMapper;

    private ConsultationSummaryQueryImpl impl() {
        return new ConsultationSummaryQueryImpl(summaryMapper, consultationMapper);
    }

    private ConsultationSummary summary(long id, long consultationId, String complaint, String text) {
        ConsultationSummary s = new ConsultationSummary();
        s.setId(id);
        s.setConsultationId(consultationId);
        s.setStatus("READY");
        s.setChiefComplaint(complaint);
        s.setSummaryText(text);
        s.setUpdatedAt(LocalDateTime.of(2026, 12, 10, 10, 0));
        return s;
    }

    private ConsultationRow row(String topic, String topicName) {
        ConsultationRow row = new ConsultationRow();
        row.setId(200L);
        row.setPatientId(42L);
        row.setTopic(topic);
        row.setTopicName(topicName);
        return row;
    }

    @Test
    void 返回摘要并补全主题名() {
        when(summaryMapper.selectRecentByPatient(eq(42L), eq(5)))
                .thenReturn(List.of(summary(1L, 100L, "餐后血糖高", "控制饮食，复测。")));
        when(consultationMapper.find(100L)).thenReturn(row("GLUCOSE", "血糖管理"));

        List<ConsultationSummaryQuery.Item> items = impl().list(42L, 5);

        assertThat(items).hasSize(1);
        assertThat(items.get(0).consultationId()).isEqualTo(100L);
        assertThat(items.get(0).topic()).isEqualTo("血糖管理");
        assertThat(items.get(0).chiefComplaint()).isEqualTo("餐后血糖高");
        assertThat(items.get(0).summaryText()).isEqualTo("控制饮食，复测。");
        assertThat(items.get(0).generatedAt()).isEqualTo("2026-12-10T10:00");
    }

    @Test
    void 主题名为空时回退主题编码() {
        when(summaryMapper.selectRecentByPatient(eq(42L), eq(5)))
                .thenReturn(List.of(summary(1L, 100L, "用药", "按医嘱服用。")));
        when(consultationMapper.find(100L)).thenReturn(row("MEDICATION", null));

        List<ConsultationSummaryQuery.Item> items = impl().list(42L, 5);

        assertThat(items.get(0).topic()).isEqualTo("MEDICATION");
    }

    @Test
    void 问诊单查不到时主题为空字符串而不是空指针() {
        when(summaryMapper.selectRecentByPatient(eq(42L), eq(5)))
                .thenReturn(List.of(summary(1L, 100L, "用药", "按医嘱服用。")));
        when(consultationMapper.find(100L)).thenReturn(null);

        List<ConsultationSummaryQuery.Item> items = impl().list(42L, 5);

        assertThat(items.get(0).topic()).isEmpty();
    }

    @Test
    void 没有摘要时返回空列表() {
        when(summaryMapper.selectRecentByPatient(eq(42L), eq(5))).thenReturn(List.of());

        assertThat(impl().list(42L, 5)).isEmpty();
    }

    @Test
    void 条数被夹到一至十() {
        when(summaryMapper.selectRecentByPatient(eq(42L), eq(10))).thenReturn(List.of());

        impl().list(42L, 999);

        // 999 应被夹到 10（而不是直接透传），调用参数即为证据
        org.mockito.Mockito.verify(summaryMapper).selectRecentByPatient(eq(42L), eq(10));
    }
}

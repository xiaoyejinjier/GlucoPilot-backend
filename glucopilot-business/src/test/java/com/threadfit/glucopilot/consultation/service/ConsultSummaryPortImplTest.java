package com.threadfit.glucopilot.consultation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryInput;
import com.threadfit.glucopilot.common.util.JsonUtils;
import com.threadfit.glucopilot.consultation.entity.ConsultationReport;
import com.threadfit.glucopilot.consultation.entity.ConsultationRow;
import com.threadfit.glucopilot.consultation.mapper.ConsultationMapper;
import com.threadfit.glucopilot.consultation.mapper.ConsultationSummaryMapper;
import com.threadfit.glucopilot.glucose.entity.GlucoseNode;
import com.threadfit.glucopilot.glucose.entity.GlucoseRecord;
import com.threadfit.glucopilot.glucose.period.service.GlucosePeriodService;
import com.threadfit.glucopilot.glucose.record.service.GlucoseRecordService;
import com.threadfit.glucopilot.profile.health.entity.UserHealthChange;
import com.threadfit.glucopilot.profile.health.mapper.UserHealthChangeMapper;
import com.threadfit.glucopilot.profile.health.service.HealthProfileService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * {@link ConsultSummaryPortImpl} 的单元测试：重点验证「同期健康数据快照」的聚合口径与降级。
 *
 * <p>7 个依赖里 6 个用 Mockito，唯独 {@link JsonUtils} 用真实的 {@link ObjectMapper} 实例——
 * 序列化是整个快照的落地点，mock 掉它等于没测。</p>
 */
@ExtendWith(MockitoExtension.class)
class ConsultSummaryPortImplTest {

    @Mock
    private ConsultationMapper consultationMapper;

    @Mock
    private ConsultationSummaryMapper summaryMapper;

    @Mock
    private GlucoseRecordService glucoseRecordService;

    @Mock
    private GlucosePeriodService glucosePeriodService;

    @Mock
    private HealthProfileService healthProfileService;

    @Mock
    private UserHealthChangeMapper userHealthChangeMapper;

    private ConsultSummaryPortImpl port;

    @BeforeEach
    void setUp() {
        port = new ConsultSummaryPortImpl(
                consultationMapper, summaryMapper, glucoseRecordService,
                glucosePeriodService, healthProfileService, userHealthChangeMapper,
                new JsonUtils(new ObjectMapper()));
    }

    private ConsultationRow row(String topic, String topicName) {
        ConsultationRow row = new ConsultationRow();
        row.setId(100L);
        row.setPatientId(42L);
        row.setTopic(topic);
        row.setTopicName(topicName);
        return row;
    }

    private ConsultationReport report() {
        ConsultationReport report = new ConsultationReport();
        report.setAssessment("血糖偏高，需控制饮食。");
        report.setMedicationAdvice("二甲双胍调整为 0.5g 每日两次。");
        report.setFollowUpAdvice("两周后复测空腹血糖。");
        return report;
    }

    private GlucoseRecord glucose(String nodeCode, String value, LocalDate date) {
        GlucoseRecord r = new GlucoseRecord();
        r.setUserId(42L);
        r.setNodeCode(nodeCode);
        r.setGlucoseValue(new BigDecimal(value));
        r.setRecordDate(date);
        return r;
    }

    private GlucoseNode node(String code, int isMeal) {
        GlucoseNode n = new GlucoseNode();
        n.setNodeCode(code);
        n.setIsMeal(isMeal);
        return n;
    }

    @Test
    void loadReturnsNullWhenConsultationMissing() {
        when(consultationMapper.find(100L)).thenReturn(null);
        assertThat(port.load(100L)).isNull();
    }

    @Test
    void loadReturnsNullWhenReportMissing() {
        when(consultationMapper.find(100L)).thenReturn(row("GLUCOSE", "血糖"));
        when(consultationMapper.report(100L)).thenReturn(null);
        assertThat(port.load(100L)).isNull();
    }

    @Test
    void reportHashIsStableAndChangesWithContent() {
        when(consultationMapper.find(100L)).thenReturn(row("GLUCOSE", "血糖"));
        when(consultationMapper.report(100L)).thenReturn(report());
        ConsultSummaryInput first = port.load(100L);

        when(consultationMapper.report(100L)).thenReturn(report());
        ConsultSummaryInput again = port.load(100L);

        assertThat(first.reportHash()).isNotBlank().isEqualTo(again.reportHash());

        ConsultationReport changed = report();
        changed.setFollowUpAdvice("一个月后复测。");
        when(consultationMapper.report(100L)).thenReturn(changed);
        ConsultSummaryInput changedInput = port.load(100L);

        assertThat(changedInput.reportHash()).isNotEqualTo(first.reportHash());
    }

    @Test
    void glucoseTopicUsesFourteenDayWindowAndAggregates() {
        when(consultationMapper.find(100L)).thenReturn(row("GLUCOSE", "血糖"));
        when(consultationMapper.report(100L)).thenReturn(report());
        when(healthProfileService.healthViewOf(42L)).thenReturn(null);
        when(glucosePeriodService.nodeMap()).thenReturn(Map.of(
                "FASTING", node("FASTING", 0),
                "AFTER_LUNCH", node("AFTER_LUNCH", 1)));
        when(glucoseRecordService.listRange(eq(42L), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(List.of(
                        glucose("FASTING", "5.5", LocalDate.of(2026, 12, 8)),
                        glucose("AFTER_LUNCH", "12.0", LocalDate.of(2026, 12, 9)),
                        glucose("FASTING", "3.0", LocalDate.of(2026, 12, 10))));

        String snapshot = port.load(100L).dataSnapshotJson();

        assertThat(snapshot).contains("\"windowDays\":14");
        assertThat(snapshot).contains("\"recordCount\":3");
        assertThat(snapshot).contains("\"measureDays\":3");
        assertThat(snapshot).contains("\"avg\":6.83");
        assertThat(snapshot).contains("\"inRangeRate\":0.33");
        assertThat(snapshot).contains("\"lowCount\":1");
        assertThat(snapshot).contains("\"highCount\":1");
        assertThat(snapshot).contains("\"targetsFromProfile\":false");
    }

    @Test
    void medicationTopicUsesThirtyDayWindow() {
        when(consultationMapper.find(100L)).thenReturn(row("MEDICATION", "用药"));
        when(consultationMapper.report(100L)).thenReturn(report());
        when(healthProfileService.healthViewOf(42L)).thenReturn(null);
        when(glucoseRecordService.listRange(anyLong(), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(List.of());

        String snapshot = port.load(100L).dataSnapshotJson();

        assertThat(snapshot).contains("\"windowDays\":30");
        assertThat(snapshot).contains("\"thisAdjustment\":\"二甲双胍调整为 0.5g 每日两次。\"");
        assertThat(snapshot).contains("\"changes\":[]");
    }

    @Test
    void medicationChangesAreListedFromAudit() {
        when(consultationMapper.find(100L)).thenReturn(row("MEDICATION", "用药"));
        when(consultationMapper.report(100L)).thenReturn(report());
        when(healthProfileService.healthViewOf(42L)).thenReturn(null);
        when(glucoseRecordService.listRange(anyLong(), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(List.of());

        UserHealthChange change = new UserHealthChange();
        change.setOldValue("二甲双胍 0.25g 每日两次");
        change.setNewValue("二甲双胍 0.5g 每日两次");
        change.setChangeSource("DOCTOR");
        when(userHealthChangeMapper.selectFieldChanges(eq(42L), eq("medication"), any(), eq(20)))
                .thenReturn(List.of(change));

        String snapshot = port.load(100L).dataSnapshotJson();

        assertThat(snapshot).contains("\"from\":\"二甲双胍 0.25g 每日两次\"");
        assertThat(snapshot).contains("\"to\":\"二甲双胍 0.5g 每日两次\"");
        assertThat(snapshot).contains("\"source\":\"DOCTOR\"");
    }

    @Test
    void glucoseFailureDegradesToEmptyBlock() {
        when(consultationMapper.find(100L)).thenReturn(row("GLUCOSE", "血糖"));
        when(consultationMapper.report(100L)).thenReturn(report());
        when(healthProfileService.healthViewOf(42L)).thenReturn(null);
        when(glucoseRecordService.listRange(anyLong(), any(LocalDate.class), any(LocalDate.class)))
                .thenThrow(new RuntimeException("数据库不可用"));

        String snapshot = port.load(100L).dataSnapshotJson();

        assertThat(snapshot).contains("\"glucose\":{}");
        assertThat(snapshot).contains("\"windowDays\":14");
    }
}

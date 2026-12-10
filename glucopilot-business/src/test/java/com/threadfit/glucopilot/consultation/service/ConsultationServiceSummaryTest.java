package com.threadfit.glucopilot.consultation.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.util.JsonUtils;
import com.threadfit.glucopilot.ai.business.consultsum.ConsultSummaryPort;
import com.threadfit.glucopilot.ai.business.consultsum.mq.ConsultSummaryJobs;
import com.threadfit.glucopilot.consultation.dto.ConsultationDtos.SummaryView;
import com.threadfit.glucopilot.consultation.entity.ConsultationRow;
import com.threadfit.glucopilot.consultation.entity.ConsultationSummary;
import com.threadfit.glucopilot.consultation.entity.DoctorProfile;
import com.threadfit.glucopilot.consultation.mapper.ConsultationMapper;
import com.threadfit.glucopilot.consultation.mapper.ConsultationSummaryMapper;
import com.threadfit.glucopilot.payment.mapper.SandboxPaymentMapper;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

/** {@link ConsultationService#summary(long, long)} 的单元测试：只测可见范围与 JSON 字段解析，不碰数据库。 */
class ConsultationServiceSummaryTest {
    private final ConsultationMapper mapper = mock(ConsultationMapper.class);
    private final SandboxPaymentMapper wallets = mock(SandboxPaymentMapper.class);
    private final ConsultSummaryPort summaryPort = mock(ConsultSummaryPort.class);
    private final ConsultSummaryJobs summaryJobs = mock(ConsultSummaryJobs.class);
    private final ConsultationSummaryMapper summaryMapper = mock(ConsultationSummaryMapper.class);
    private final JsonUtils jsonUtils = new JsonUtils(new tools.jackson.databind.ObjectMapper());
    private final ConsultationService service =
            new ConsultationService(mapper, wallets, summaryPort, summaryJobs, summaryMapper, jsonUtils);

    private final long id = 7L;
    private final long patient = 11L;
    private final long doctor = 22L;
    private final long stranger = 33L;

    /** 造一个求助行：patientId 固定为患者，doctorUserId 可空（WAITING 还没人接）。 */
    private ConsultationRow row(Long doctorUserId) {
        var r = mock(ConsultationRow.class);
        when(r.getId()).thenReturn(id);
        when(r.getPatientId()).thenReturn(patient);
        when(r.getDoctorUserId()).thenReturn(doctorUserId);
        return r;
    }

    /** 造一条 READY 摘要：所有字段都有值，供「全字段解析」用例复用。 */
    private ConsultationSummary readySummary() {
        var s = mock(ConsultationSummary.class);
        when(s.getStatus()).thenReturn("READY");
        when(s.getChiefComplaint()).thenReturn("主诉：餐后血糖偏高");
        when(s.getAssessmentDigest()).thenReturn("评估：糖耐量异常");
        when(s.getMedicationActionsJson())
                .thenReturn("[{\"action\":\"加药\",\"drug\":\"二甲双胍\",\"note\":\"每日一次\"}]");
        when(s.getLifestyleActionsJson())
                .thenReturn("[{\"action\":\"运动\",\"note\":\"每天快走30分钟\"}]");
        when(s.getFollowUp()).thenReturn("两周后复诊");
        when(s.getRedFlagsJson()).thenReturn("[\"低血糖风险\"]");
        when(s.getDataSnapshotJson()).thenReturn("{\"glucose\":\"6.2mmol/L\"}");
        when(s.getSummaryText()).thenReturn("建议控制主食并坚持运动。");
        when(s.getAiModel()).thenReturn("deepseek-v4-pro");
        when(s.getAiPromptVer()).thenReturn("v1");
        when(s.getUpdatedAt()).thenReturn(LocalDateTime.of(2026, 12, 10, 10, 0));
        return s;
    }

    /** 让 mapper.find(id) 返回患者行。返回行对象供用例复用，避免在 thenReturn 里现造 mock（会触发 UnfinishedStubbing）。 */
    private ConsultationRow givenCase(Long doctorUserId) {
        var r = row(doctorUserId);
        when(mapper.find(id)).thenReturn(r);
        return r;
    }

    /** 让 summaryMapper.selectByConsultationId(id) 返回给定摘要。 */
    private void givenSummary(ConsultationSummary s) {
        when(summaryMapper.selectByConsultationId(id)).thenReturn(s);
    }

    @Test
    void patientSeesReadySummaryWithAllFieldsParsed() {
        givenCase(doctor);
        givenSummary(readySummary());

        SummaryView v = service.summary(patient, id);

        assertEquals("READY", v.status());
        assertEquals("主诉：餐后血糖偏高", v.chiefComplaint());
        assertEquals("评估：糖耐量异常", v.assessmentDigest());
        assertEquals(1, v.medicationActions().size());
        assertEquals("二甲双胍", v.medicationActions().get(0).drug());
        assertEquals(1, v.lifestyleActions().size());
        assertEquals("运动", v.lifestyleActions().get(0).action());
        assertEquals("两周后复诊", v.followUp());
        assertEquals(List.of("低血糖风险"), v.redFlags());
        assertEquals("6.2mmol/L", v.dataSnapshot().get("glucose"));
        assertEquals("建议控制主食并坚持运动。", v.summaryText());
        assertEquals("deepseek-v4-pro", v.aiModel());
        assertEquals("v1", v.aiPromptVer());
    }

    @Test
    void assignedDoctorSeesSummaryWhenApproved() {
        givenCase(doctor);
        var profile = mock(DoctorProfile.class);
        when(profile.getStatus()).thenReturn("APPROVED");
        when(mapper.doctor(doctor)).thenReturn(profile);
        givenSummary(readySummary());

        SummaryView v = service.summary(doctor, id);

        assertEquals("READY", v.status());
        assertEquals("主诉：餐后血糖偏高", v.chiefComplaint());
    }

    @Test
    void strangerGetsNotFound() {
        givenCase(doctor);

        var e = assertThrows(BizException.class, () -> service.summary(stranger, id));
        assertEquals(ErrorCode.NOT_FOUND, e.getErrorCode());
    }

    @Test
    void noSummaryRowReturnsPendingPlaceholder() {
        givenCase(doctor);
        givenSummary(null);

        SummaryView v = service.summary(patient, id);

        assertEquals("PENDING", v.status());
        assertNull(v.chiefComplaint());
        assertTrue(v.medicationActions().isEmpty());
        assertTrue(v.dataSnapshot().isEmpty());
        assertNull(v.summaryText());
    }

    @Test
    void failedSummaryReturnsOnlyStatusAndReason() {
        givenCase(doctor);
        var s = mock(ConsultationSummary.class);
        when(s.getStatus()).thenReturn("FAILED");
        when(s.getFailureReason()).thenReturn("上游模型不可用");
        when(s.getUpdatedAt()).thenReturn(LocalDateTime.of(2026, 12, 10, 9, 0));
        givenSummary(s);

        SummaryView v = service.summary(patient, id);

        assertEquals("FAILED", v.status());
        assertEquals("上游模型不可用", v.failureReason());
        assertNull(v.chiefComplaint());
        assertTrue(v.medicationActions().isEmpty());
        assertTrue(v.redFlags().isEmpty());
    }

    @Test
    void malformedJsonDegradesToEmptyLists() {
        givenCase(doctor);
        var s = readySummary();
        when(s.getMedicationActionsJson()).thenReturn("not-json");
        when(s.getRedFlagsJson()).thenReturn("[broken");
        givenSummary(s);

        SummaryView v = service.summary(patient, id);

        assertEquals("READY", v.status());
        assertTrue(v.medicationActions().isEmpty());
        assertTrue(v.redFlags().isEmpty());
    }
}

package com.threadfit.glucopilot.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.device.dto.VitalDtos;
import com.threadfit.glucopilot.device.entity.HealthVitalRecord;
import com.threadfit.glucopilot.device.mapper.HealthVitalRecordMapper;
import com.threadfit.glucopilot.device.model.UnifiedVitalSample;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class VitalManualServiceTest {

    private static final long USER = 42L;

    @Mock
    private VitalIngestService vitalIngestService;
    @Mock
    private HealthVitalRecordMapper healthVitalRecordMapper;

    private VitalManualService service;

    @BeforeEach
    void setUp() {
        service = new VitalManualService(vitalIngestService, healthVitalRecordMapper);
    }

    @Test
    void createsHrAndReturnsSummaryMetric() {
        LocalDateTime at = LocalDateTime.now().withNano(0).minusMinutes(5);
        when(healthVitalRecordMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(null)
                .thenAnswer(inv -> {
                    HealthVitalRecord row = new HealthVitalRecord();
                    row.setMetricType("HR");
                    row.setHrBpm(new BigDecimal("72"));
                    row.setRecordedAt(at);
                    row.setIsPrimary(1);
                    row.setProvider(VitalManualService.PROVIDER_MANUAL);
                    row.setExternalId("manual:req-1");
                    return row;
                });
        when(vitalIngestService.ingest(eq(USER), isNull(), eq("MANUAL"), anyList(), isNull()))
                .thenReturn(new VitalIngestService.IngestStats(1, 1));

        VitalDtos.CreateRequest request = new VitalDtos.CreateRequest(
                "HR", at, "req-1",
                null, null, new BigDecimal("72"),
                null, null, null, null,
                null, null, null, null, null);

        VitalDtos.SummaryMetric result = service.create(USER, request, null);

        assertEquals("HR", result.getMetricType());
        assertEquals("72", result.getDisplayValue());
        assertEquals("bpm", result.getUnit());
        assertEquals("手动录入", result.getDeviceName());
        assertNull(result.getDeviceId());
        assertTrue(Boolean.TRUE.equals(result.getIsPrimary()));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<UnifiedVitalSample>> samples = ArgumentCaptor.forClass(List.class);
        verify(vitalIngestService).ingest(eq(USER), isNull(), eq("MANUAL"), samples.capture(), isNull());
        assertEquals(1, samples.getValue().size());
        assertEquals("manual:req-1", samples.getValue().getFirst().externalId());
    }

    @Test
    void idempotentReturnsExistingWithoutIngest() {
        LocalDateTime at = LocalDateTime.now().withNano(0).minusHours(1);
        HealthVitalRecord existing = new HealthVitalRecord();
        existing.setMetricType("BP");
        existing.setSystolic(new BigDecimal("120"));
        existing.setDiastolic(new BigDecimal("80"));
        existing.setRecordedAt(at);
        existing.setIsPrimary(1);
        existing.setExternalId("manual:idem-key");
        when(healthVitalRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        VitalDtos.CreateRequest request = new VitalDtos.CreateRequest(
                "BP", at, null,
                new BigDecimal("999"), new BigDecimal("1"), null,
                null, null, null, null,
                null, null, null, null, null);

        VitalDtos.SummaryMetric result = service.create(USER, request, "idem-key");

        assertEquals("120/80", result.getDisplayValue());
        assertEquals("mmHg", result.getUnit());
        verify(vitalIngestService, never()).ingest(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsIncompleteBpAndFutureTime() {
        LocalDateTime future = LocalDateTime.now().plusHours(1);
        VitalDtos.CreateRequest incomplete = new VitalDtos.CreateRequest(
                "BP", LocalDateTime.now().minusMinutes(1), "x",
                new BigDecimal("120"), null, null,
                null, null, null, null,
                null, null, null, null, null);
        BizException missing = assertThrows(BizException.class, () -> service.create(USER, incomplete, null));
        assertEquals(ErrorCode.BAD_REQUEST, missing.getErrorCode());

        VitalDtos.CreateRequest futureReq = new VitalDtos.CreateRequest(
                "HR", future, "y",
                null, null, new BigDecimal("70"),
                null, null, null, null,
                null, null, null, null, null);
        BizException late = assertThrows(BizException.class, () -> service.create(USER, futureReq, null));
        assertEquals(ErrorCode.BAD_REQUEST, late.getErrorCode());
        verify(vitalIngestService, never()).ingest(any(), any(), any(), any(), any());
    }

    @Test
    void headerIdempotencyKeyUsedWhenBodyEmpty() {
        LocalDateTime at = LocalDateTime.now().withNano(0).minusMinutes(2);
        HealthVitalRecord existing = new HealthVitalRecord();
        existing.setMetricType("SPO2");
        existing.setSpo2Pct(new BigDecimal("98"));
        existing.setRecordedAt(at);
        existing.setIsPrimary(1);
        existing.setExternalId("manual:hdr-1");
        when(healthVitalRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        VitalDtos.CreateRequest request = new VitalDtos.CreateRequest(
                "SPO2", at, "  ",
                null, null, null, new BigDecimal("98"),
                null, null, null,
                null, null, null, null, null);

        VitalDtos.SummaryMetric result = service.create(USER, request, "hdr-1");
        assertEquals("98", result.getDisplayValue());
        verify(vitalIngestService, never()).ingest(any(), any(), any(), any(), any());
    }
}

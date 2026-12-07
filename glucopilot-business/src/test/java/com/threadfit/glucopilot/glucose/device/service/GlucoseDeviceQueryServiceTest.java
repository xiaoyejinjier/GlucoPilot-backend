package com.threadfit.glucopilot.glucose.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.threadfit.glucopilot.device.adapter.support.DeviceCategories;
import com.threadfit.glucopilot.device.entity.DeviceSyncSample;
import com.threadfit.glucopilot.device.entity.UserDevice;
import com.threadfit.glucopilot.device.mapper.DeviceSyncSampleMapper;
import com.threadfit.glucopilot.device.mapper.UserDeviceMapper;
import com.threadfit.glucopilot.glucose.dto.GlucoseDeviceDtos;
import com.threadfit.glucopilot.glucose.entity.GlucoseRecord;
import com.threadfit.glucopilot.glucose.record.service.GlucoseRecordService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GlucoseDeviceQueryServiceTest {

    @Mock DeviceSyncSampleMapper deviceSyncSampleMapper;
    @Mock UserDeviceMapper userDeviceMapper;
    @Mock GlucoseRecordService glucoseRecordService;

    GlucoseDeviceQueryService service;

    @BeforeEach
    void setUp() {
        service = new GlucoseDeviceQueryService(
                deviceSyncSampleMapper, userDeviceMapper, glucoseRecordService);
    }

    @Test
    void latestUsesGlucoseRecordAndListsDevicesWithSamples() {
        LocalDate date = LocalDate.of(2026, 12, 4);
        GlucoseRecord latest = new GlucoseRecord();
        latest.setNodeCode("before_breakfast");
        latest.setGlucoseValue(new BigDecimal("7.2"));
        latest.setRecordedAt(LocalDateTime.of(2026, 12, 4, 8, 0));
        when(glucoseRecordService.listRange(1L, date, date)).thenReturn(List.of(latest));

        DeviceSyncSample a = sample(11L, 101L, "before_breakfast", "6.1", "2026-12-04T07:00:00");
        DeviceSyncSample b = sample(12L, 102L, "before_breakfast", "8.8", "2026-12-04T07:30:00");
        when(deviceSyncSampleMapper.selectList(ArgumentMatchers.<LambdaQueryWrapper<DeviceSyncSample>>any()))
                .thenReturn(List.of(b, a));
        when(userDeviceMapper.selectBatchIds(any())).thenReturn(List.of(device(101L, "仪A"), device(102L, "仪B")));

        GlucoseDeviceDtos.DeviceDayResponse resp = service.deviceDay(1L, date, null);
        assertEquals("LATEST", resp.getSource());
        assertNull(resp.getSelectedDeviceId());
        assertEquals(1, resp.getNodes().size());
        assertEquals(new BigDecimal("7.2"), resp.getNodes().getFirst().getGlucoseValue());
        assertEquals(2, resp.getDeviceOptions().size());
    }

    @Test
    void switchDeviceReturnsThatDeviceSnapshot() {
        LocalDate date = LocalDate.of(2026, 12, 4);
        DeviceSyncSample a = sample(11L, 101L, "before_breakfast", "6.1", "2026-12-04T07:00:00");
        DeviceSyncSample b = sample(12L, 102L, "before_breakfast", "8.8", "2026-12-04T07:30:00");
        when(deviceSyncSampleMapper.selectList(ArgumentMatchers.<LambdaQueryWrapper<DeviceSyncSample>>any()))
                .thenReturn(List.of(b, a));
        when(userDeviceMapper.selectBatchIds(any())).thenReturn(List.of(device(101L, "仪A"), device(102L, "仪B")));

        GlucoseDeviceDtos.DeviceDayResponse resp = service.deviceDay(1L, date, 101L);
        assertEquals("DEVICE_SYNC", resp.getSource());
        assertEquals("101", resp.getSelectedDeviceId());
        assertEquals(new BigDecimal("6.1"), resp.getNodes().getFirst().getGlucoseValue());
    }

    @Test
    void unknownDeviceFallsBackToLatest() {
        LocalDate date = LocalDate.of(2026, 12, 4);
        when(deviceSyncSampleMapper.selectList(ArgumentMatchers.<LambdaQueryWrapper<DeviceSyncSample>>any()))
                .thenReturn(List.of(sample(11L, 101L, "before_breakfast", "6.1", "2026-12-04T07:00:00")));
        when(userDeviceMapper.selectBatchIds(any())).thenReturn(List.of(device(101L, "仪A")));
        when(glucoseRecordService.listRange(eq(1L), eq(date), eq(date))).thenReturn(List.of());

        GlucoseDeviceDtos.DeviceDayResponse resp = service.deviceDay(1L, date, 999L);
        assertEquals("LATEST", resp.getSource());
        assertNull(resp.getSelectedDeviceId());
        assertTrue(resp.getNodes().isEmpty());
    }

    private static DeviceSyncSample sample(
            Long id, Long deviceId, String node, String value, String at) {
        DeviceSyncSample sample = new DeviceSyncSample();
        sample.setId(id);
        sample.setUserId(1L);
        sample.setDeviceId(deviceId);
        sample.setNodeCode(node);
        sample.setGlucoseValue(new BigDecimal(value));
        sample.setRecordedAt(LocalDateTime.parse(at));
        return sample;
    }

    private static UserDevice device(Long id, String name) {
        UserDevice device = new UserDevice();
        device.setId(id);
        device.setDeviceName(name);
        device.setDeviceCategory(DeviceCategories.CGM);
        return device;
    }
}

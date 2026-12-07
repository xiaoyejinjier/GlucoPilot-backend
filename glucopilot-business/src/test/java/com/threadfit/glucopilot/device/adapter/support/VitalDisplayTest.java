package com.threadfit.glucopilot.device.adapter.support;

import com.threadfit.glucopilot.device.dto.DeviceDtos;
import com.threadfit.glucopilot.device.entity.DeviceSyncVitalSample;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VitalDisplayTest {

    @Test
    void formatsBloodPressure() {
        DeviceSyncVitalSample sample = new DeviceSyncVitalSample();
        sample.setMetricType(VitalMetricTypes.BP);
        sample.setRecordedAt(LocalDateTime.of(2026, 12, 3, 8, 0));
        sample.setSystolic(new BigDecimal("118"));
        sample.setDiastolic(new BigDecimal("76"));
        DeviceDtos.VitalSyncSamplePoint point = VitalDisplay.toPoint(sample);
        assertEquals("118/76", point.getDisplayValue());
        assertEquals("mmHg", point.getUnit());
    }

    @Test
    void formatsSleepHours() {
        DeviceSyncVitalSample sample = new DeviceSyncVitalSample();
        sample.setMetricType(VitalMetricTypes.SLEEP);
        sample.setSleepTotalMin(450);
        DeviceDtos.VitalSyncSamplePoint point = VitalDisplay.toPoint(sample);
        assertEquals("7.5", point.getDisplayValue());
        assertEquals("h", point.getUnit());
    }
}

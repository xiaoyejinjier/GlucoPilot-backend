package com.threadfit.glucopilot.device.adapter.support;

import com.threadfit.glucopilot.device.dto.DeviceDtos;
import com.threadfit.glucopilot.device.entity.DeviceSyncVitalSample;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 体征样本展示值格式化（同步流水只读接口复用）。 */
public final class VitalDisplay {

    private VitalDisplay() {
    }

    public static DeviceDtos.VitalSyncSamplePoint toPoint(DeviceSyncVitalSample sample) {
        Display d = displayOf(sample);
        return DeviceDtos.VitalSyncSamplePoint.builder()
                .metricType(sample.getMetricType())
                .recordedAt(sample.getRecordedAt())
                .displayValue(d.value())
                .unit(d.unit())
                .systolic(sample.getSystolic())
                .diastolic(sample.getDiastolic())
                .hrBpm(sample.getHrBpm())
                .spo2Pct(sample.getSpo2Pct())
                .weightKg(sample.getWeightKg())
                .bmi(sample.getBmi())
                .bodyFatPct(sample.getBodyFatPct())
                .sleepTotalMin(sample.getSleepTotalMin())
                .build();
    }

    private static Display displayOf(DeviceSyncVitalSample row) {
        String type = row.getMetricType() == null ? "" : row.getMetricType();
        return switch (type) {
            case VitalMetricTypes.BP -> new Display(num(row.getSystolic()) + "/" + num(row.getDiastolic()), "mmHg");
            case VitalMetricTypes.HR -> new Display(num(row.getHrBpm()), "bpm");
            case VitalMetricTypes.SPO2 -> new Display(num(row.getSpo2Pct()), "%");
            case VitalMetricTypes.WEIGHT -> new Display(num(row.getWeightKg()), "kg");
            case VitalMetricTypes.SLEEP -> new Display(minutesToHours(row.getSleepTotalMin()), "h");
            default -> new Display("-", "");
        };
    }

    private static String num(BigDecimal v) {
        return v == null ? "-" : v.stripTrailingZeros().toPlainString();
    }

    private static String minutesToHours(Integer minutes) {
        if (minutes == null) {
            return "-";
        }
        BigDecimal hours = BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 1, RoundingMode.HALF_UP);
        return hours.stripTrailingZeros().toPlainString();
    }

    private record Display(String value, String unit) {
    }
}

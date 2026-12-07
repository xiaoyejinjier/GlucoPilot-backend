package com.threadfit.glucopilot.device.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 厂商适配器输出的统一体征样本（非血糖）。
 */
public record UnifiedVitalSample(
        String metricType,
        LocalDate recordDate,
        LocalDateTime recordedAt,
        String externalId,
        BigDecimal systolic,
        BigDecimal diastolic,
        BigDecimal hrBpm,
        BigDecimal spo2Pct,
        BigDecimal weightKg,
        BigDecimal bmi,
        BigDecimal bodyFatPct,
        Integer sleepTotalMin,
        Integer sleepDeepMin,
        Integer sleepRemMin,
        Integer sleepLightMin,
        Integer sleepAwakeMin
) {
    public boolean hasCompletePrimaryFields() {
        return switch (metricType) {
            case "BP" -> systolic != null && diastolic != null;
            case "HR" -> hrBpm != null;
            case "SPO2" -> spo2Pct != null;
            case "WEIGHT" -> weightKg != null;
            case "SLEEP" -> sleepTotalMin != null;
            default -> false;
        };
    }
}

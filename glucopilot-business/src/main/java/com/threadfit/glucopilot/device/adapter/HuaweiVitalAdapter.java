package com.threadfit.glucopilot.device.adapter;

import com.threadfit.glucopilot.device.adapter.support.VitalMetricTypes;
import com.threadfit.glucopilot.device.model.UnifiedVitalSample;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 华为多体征归一：消费 {@code { "vitals": [ ... ] }}（由云客户端规整）。
 */
@Component
public class HuaweiVitalAdapter {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public List<UnifiedVitalSample> adapt(JsonNode rawPayload) {
        List<UnifiedVitalSample> out = new ArrayList<>();
        if (rawPayload == null || rawPayload.isNull()) {
            return out;
        }
        JsonNode array = rawPayload.has("vitals") ? rawPayload.get("vitals") : rawPayload;
        if (array == null || !array.isArray()) {
            return out;
        }
        for (JsonNode row : array) {
            if (row == null || row.isNull()) {
                continue;
            }
            String metric = text(row, "metricType");
            if (!StringUtils.hasText(metric)) {
                continue;
            }
            try {
                metric = VitalMetricTypes.normalize(metric);
            } catch (RuntimeException ex) {
                continue;
            }
            LocalDateTime at = parseTime(row);
            UnifiedVitalSample sample = switch (metric) {
                case VitalMetricTypes.BP -> new UnifiedVitalSample(
                        metric, at.toLocalDate(), at, text(row, "externalId"),
                        decimal(row, "systolic"), decimal(row, "diastolic"),
                        null, null, null, null, null, null, null, null, null, null);
                case VitalMetricTypes.HR -> new UnifiedVitalSample(
                        metric, at.toLocalDate(), at, text(row, "externalId"),
                        null, null, decimal(row, "hrBpm"),
                        null, null, null, null, null, null, null, null, null);
                case VitalMetricTypes.SPO2 -> new UnifiedVitalSample(
                        metric, at.toLocalDate(), at, text(row, "externalId"),
                        null, null, null, decimal(row, "spo2Pct"),
                        null, null, null, null, null, null, null, null);
                case VitalMetricTypes.WEIGHT -> new UnifiedVitalSample(
                        metric, at.toLocalDate(), at, text(row, "externalId"),
                        null, null, null, null,
                        decimal(row, "weightKg"), decimal(row, "bmi"), decimal(row, "bodyFatPct"),
                        null, null, null, null, null);
                case VitalMetricTypes.SLEEP -> new UnifiedVitalSample(
                        metric, at.toLocalDate(), at, text(row, "externalId"),
                        null, null, null, null, null, null, null,
                        intVal(row, "sleepTotalMin"), intVal(row, "sleepDeepMin"),
                        intVal(row, "sleepRemMin"), intVal(row, "sleepLightMin"),
                        intVal(row, "sleepAwakeMin"));
                default -> null;
            };
            if (sample != null && sample.hasCompletePrimaryFields()) {
                out.add(sample);
            }
        }
        return out;
    }

    private static LocalDateTime parseTime(JsonNode row) {
        JsonNode v = row.get("recordedAt");
        if (v == null || v.isNull()) {
            v = row.get("startTime");
        }
        if (v == null || v.isNull()) {
            return LocalDateTime.now(ZONE);
        }
        if (v.isTextual()) {
            try {
                return LocalDateTime.parse(v.asText());
            } catch (Exception ignored) {
                return LocalDateTime.now(ZONE);
            }
        }
        long epoch = v.asLong();
        if (epoch > 1_000_000_000_000_000L) {
            epoch = epoch / 1_000_000L;
        } else if (epoch > 1_000_000_000_000L) {
            // already ms
        } else {
            epoch = epoch * 1000L;
        }
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epoch), ZONE);
    }

    private static String text(JsonNode row, String field) {
        JsonNode v = row.get(field);
        if (v == null || v.isNull() || !StringUtils.hasText(v.asText())) {
            return null;
        }
        return v.asText();
    }

    private static BigDecimal decimal(JsonNode row, String field) {
        JsonNode v = row.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        try {
            return new BigDecimal(v.asText());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Integer intVal(JsonNode row, String field) {
        JsonNode v = row.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        try {
            return Integer.valueOf(v.asText());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}

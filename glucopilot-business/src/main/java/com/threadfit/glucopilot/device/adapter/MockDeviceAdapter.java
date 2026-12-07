package com.threadfit.glucopilot.device.adapter;

import tools.jackson.databind.JsonNode;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.constant.GlucoseNodes;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.device.adapter.support.DeviceProviders;
import com.threadfit.glucopilot.device.adapter.support.UnitConversion;
import com.threadfit.glucopilot.device.model.UnifiedGlucoseSample;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * MOCK：payload = { "readings": [ { recordDate, nodeCode, value, unit, recordedAt?, externalRecordId } ], "vitals"? }
 * recordedAt 可选；缺省时按节点默认时刻落在 recordDate 上（不再一律用 now）。
 */
@Component
public class MockDeviceAdapter implements DevicePayloadAdapter {

    @Override
    public String provider() {
        return DeviceProviders.MOCK;
    }

    @Override
    public List<UnifiedGlucoseSample> adapt(JsonNode rawPayload) {
        if (rawPayload == null || rawPayload.isNull()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "MOCK payload 不能为空");
        }
        JsonNode readings = rawPayload.has("readings") ? rawPayload.get("readings") : rawPayload;
        if (readings == null || !readings.isArray() || readings.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "MOCK readings 不能为空");
        }
        List<UnifiedGlucoseSample> samples = new ArrayList<>();
        for (JsonNode row : readings) {
            if (row == null || row.isNull()) {
                continue;
            }
            LocalDate recordDate = parseRecordDate(requireText(row, "recordDate"));
            String nodeCode = requireText(row, "nodeCode");
            if (!GlucoseNodes.isGlucoseNode(nodeCode)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "非法血糖节点: " + nodeCode);
            }
            BigDecimal value = parseValue(requireText(row, "value"));
            String unit = textOrNull(row, "unit");
            BigDecimal mmol = UnitConversion.toMmolL(value, unit);
            String externalId = textOrNull(row, "externalRecordId");
            LocalDateTime recordedAt = parseRecordedAt(row, recordDate, nodeCode);
            samples.add(new UnifiedGlucoseSample(recordDate, nodeCode, mmol, recordedAt, externalId));
        }
        if (samples.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "MOCK readings 不能为空");
        }
        return samples;
    }

    private static LocalDate parseRecordDate(String raw) {
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "非法日期: " + raw);
        }
    }

    private static LocalDateTime parseRecordedAt(JsonNode row, LocalDate recordDate, String nodeCode) {
        String raw = textOrNull(row, "recordedAt");
        if (raw == null) {
            return recordDate.atTime(defaultTimeForNode(nodeCode));
        }
        try {
            return LocalDateTime.parse(raw);
        } catch (DateTimeParseException ignored) {
            // fall through
        }
        try {
            return java.time.OffsetDateTime.parse(raw).toLocalDateTime();
        } catch (DateTimeParseException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "非法记录时间: " + raw);
        }
    }

    private static java.time.LocalTime defaultTimeForNode(String nodeCode) {
        return switch (nodeCode) {
            case "before_breakfast" -> java.time.LocalTime.of(7, 30);
            case "after_breakfast" -> java.time.LocalTime.of(9, 0);
            case "before_lunch" -> java.time.LocalTime.of(11, 30);
            case "after_lunch" -> java.time.LocalTime.of(13, 30);
            case "before_dinner" -> java.time.LocalTime.of(17, 30);
            case "after_dinner" -> java.time.LocalTime.of(19, 30);
            case "before_sleep" -> java.time.LocalTime.of(22, 0);
            case "midnight" -> java.time.LocalTime.of(0, 30);
            case "dawn" -> java.time.LocalTime.of(3, 0);
            default -> java.time.LocalTime.of(12, 0);
        };
    }

    private static BigDecimal parseValue(String raw) {
        try {
            return new BigDecimal(raw);
        } catch (NumberFormatException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "非法血糖值: " + raw);
        }
    }

    private static String requireText(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull() || !StringUtils.hasText(v.asText())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少字段: " + field);
        }
        return v.asText().trim();
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull() || !StringUtils.hasText(v.asText())) {
            return null;
        }
        return v.asText().trim();
    }
}

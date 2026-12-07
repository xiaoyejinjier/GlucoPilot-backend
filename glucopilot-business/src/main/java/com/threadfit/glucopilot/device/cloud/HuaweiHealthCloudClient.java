package com.threadfit.glucopilot.device.cloud;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;

/**
 * 华为 Health Kit 云端拉取：血糖 samplePoints + 多体征 vitals JSON。
 */
@Component
public class HuaweiHealthCloudClient {

    private static final String[] VITAL_DATA_TYPES = {
            "com.huawei.instantaneous.blood_pressure",
            "com.huawei.instantaneous.heart_rate",
            "com.huawei.instantaneous.spo2",
            "com.huawei.instantaneous.body_weight",
            "com.huawei.continuous.sleep.fragment"
    };

    private final HuaweiCloudProperties props;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public HuaweiHealthCloudClient(
            DeviceCloudProperties cloudProperties,
            @Qualifier("deviceCloudRestClient") RestClient restClient,
            ObjectMapper objectMapper) {
        this.props = cloudProperties.getHuawei() != null ? cloudProperties.getHuawei() : new HuaweiCloudProperties();
        this.restClient = restClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 拉取近 {@code days} 天血糖样本，归一为 {@code { "samplePoints": [...] }}。
     */
    public JsonNode fetchGlucoseSamplePoints(String accessToken, int days) {
        JsonNode raw = polymerize(accessToken, days, "com.huawei.instantaneous.blood_glucose");
        return normalize(raw);
    }

    /**
     * 拉取近 {@code days} 天多体征，归一为 {@code { "vitals": [ ... ] }}。
     * 无数据或解析失败时返回空 vitals，不抛错。
     */
    public JsonNode fetchVitalPayload(String accessToken, int days) {
        ObjectNode out = objectMapper.createObjectNode();
        ArrayNode vitals = out.putArray("vitals");
        try {
            JsonNode raw = polymerize(accessToken, days, VITAL_DATA_TYPES);
            JsonNode pointsRoot = normalize(raw);
            JsonNode points = pointsRoot.get("samplePoints");
            if (points == null || !points.isArray()) {
                return out;
            }
            Map<String, ObjectNode> sleepBuckets = new HashMap<>();
            for (JsonNode point : points) {
                appendVitalFromPoint(vitals, sleepBuckets, point);
            }
            sleepBuckets.values().forEach(vitals::add);
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            // 体征拉取失败不阻断血糖：返回空列表
            return out;
        }
        return out;
    }

    private JsonNode polymerize(String accessToken, int days, String... dataTypeNames) {
        if (!StringUtils.hasText(accessToken)) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "缺少华为访问令牌");
        }
        Instant end = Instant.now();
        Instant start = end.minus(Math.max(1, days), ChronoUnit.DAYS);
        URI uri = UriComponentsBuilder.fromUriString(trimSlash(props.getApiBase()) + "/sampleSet:polymerize")
                .queryParam("startTime", start.toEpochMilli())
                .queryParam("endTime", end.toEpochMilli())
                .build(true)
                .toUri();

        ObjectNode requestBody = objectMapper.createObjectNode();
        ArrayNode dataTypes = requestBody.putArray("polymerizeWith");
        for (String name : dataTypeNames) {
            dataTypes.addObject().put("dataTypeName", name);
        }

        try {
            String raw = restClient.post()
                    .uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(objectMapper.writeValueAsString(requestBody))
                    .retrieve()
                    .body(String.class);
            return objectMapper.readTree(Objects.requireNonNullElse(raw, "{}"));
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "华为健康云拉取失败");
        }
    }

    private void appendVitalFromPoint(ArrayNode vitals, Map<String, ObjectNode> sleepBuckets, JsonNode point) {
        String dataType = firstText(point, "dataTypeName", "dataType");
        long startMs = longVal(point, "startTime");
        long endMs = longVal(point, "endTime");
        Map<String, String> fields = fieldMap(point);
        if (dataType != null && dataType.contains("blood_pressure")) {
            ObjectNode row = vitals.addObject();
            row.put("metricType", "BP");
            row.put("startTime", startMs);
            putNum(row, "systolic", fields, "systolic_pressure", "systolic");
            putNum(row, "diastolic", fields, "diastolic_pressure", "diastolic");
            row.put("externalId", "bp-" + startMs);
            return;
        }
        if (dataType != null && dataType.contains("heart_rate")) {
            ObjectNode row = vitals.addObject();
            row.put("metricType", "HR");
            row.put("startTime", startMs);
            putNum(row, "hrBpm", fields, "bpm", "heart_rate");
            row.put("externalId", "hr-" + startMs);
            return;
        }
        if (dataType != null && dataType.contains("spo2")) {
            ObjectNode row = vitals.addObject();
            row.put("metricType", "SPO2");
            row.put("startTime", startMs);
            putNum(row, "spo2Pct", fields, "saturation", "spo2");
            row.put("externalId", "spo2-" + startMs);
            return;
        }
        if (dataType != null && dataType.contains("body_weight")) {
            ObjectNode row = vitals.addObject();
            row.put("metricType", "WEIGHT");
            row.put("startTime", startMs);
            putNum(row, "weightKg", fields, "body_weight", "weight");
            putNum(row, "bmi", fields, "bmi");
            putNum(row, "bodyFatPct", fields, "body_fat_rate", "body_fat");
            row.put("externalId", "weight-" + startMs);
            return;
        }
        if (dataType != null && dataType.contains("sleep")) {
            int state = parseInt(fields.get("sleep_state"), 0);
            long durationMin = Math.max(0, Duration.ofMillis(Math.max(0, endMs - startMs)).toMinutes());
            // 按结束日归桶（起床日）
            String bucket = String.valueOf(endMs > 0 ? endMs / 86_400_000L : startMs / 86_400_000L);
            ObjectNode sleep = sleepBuckets.computeIfAbsent(bucket, k -> {
                ObjectNode n = objectMapper.createObjectNode();
                n.put("metricType", "SLEEP");
                n.put("startTime", endMs > 0 ? endMs : startMs);
                n.put("sleepTotalMin", 0);
                n.put("sleepDeepMin", 0);
                n.put("sleepRemMin", 0);
                n.put("sleepLightMin", 0);
                n.put("sleepAwakeMin", 0);
                n.put("externalId", "sleep-" + k);
                return n;
            });
            sleep.put("sleepTotalMin", sleep.get("sleepTotalMin").asInt() + (int) durationMin);
            switch (state) {
                case 1 -> sleep.put("sleepLightMin", sleep.get("sleepLightMin").asInt() + (int) durationMin);
                case 2 -> sleep.put("sleepRemMin", sleep.get("sleepRemMin").asInt() + (int) durationMin);
                case 3 -> sleep.put("sleepDeepMin", sleep.get("sleepDeepMin").asInt() + (int) durationMin);
                case 4 -> sleep.put("sleepAwakeMin", sleep.get("sleepAwakeMin").asInt() + (int) durationMin);
                default -> {
                }
            }
        }
    }

    private static Map<String, String> fieldMap(JsonNode point) {
        Map<String, String> map = new HashMap<>();
        JsonNode values = point.get("value");
        if (values != null && values.isArray()) {
            for (JsonNode field : values) {
                String name = firstText(field, "fieldName", "name");
                if (!StringUtils.hasText(name)) {
                    continue;
                }
                if (field.has("floatValue")) {
                    map.put(name, field.get("floatValue").asText());
                } else if (field.has("integerValue")) {
                    map.put(name, field.get("integerValue").asText());
                } else if (field.has("stringValue")) {
                    map.put(name, field.get("stringValue").asText());
                }
            }
        }
        Iterator<Map.Entry<String, JsonNode>> props = point.properties().iterator();
        while (props.hasNext()) {
            Map.Entry<String, JsonNode> e = props.next();
            if (!map.containsKey(e.getKey()) && e.getValue() != null && e.getValue().isValueNode()) {
                map.put(e.getKey(), e.getValue().asText());
            }
        }
        return map;
    }

    private static void putNum(ObjectNode row, String outKey, Map<String, String> fields, String... keys) {
        for (String key : keys) {
            String v = fields.get(key);
            if (StringUtils.hasText(v)) {
                row.put(outKey, v);
                return;
            }
        }
    }

    private static String firstText(JsonNode node, String... fields) {
        if (node == null) {
            return null;
        }
        for (String f : fields) {
            JsonNode v = node.get(f);
            if (v != null && !v.isNull() && StringUtils.hasText(v.asText())) {
                return v.asText();
            }
        }
        return null;
    }

    private static long longVal(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return 0L;
        }
        return v.asLong();
    }

    private static int parseInt(String raw, int def) {
        if (!StringUtils.hasText(raw)) {
            return def;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    /**
     * 将华为原始响应尽量规整为适配器可解析的 samplePoints；若已是该形态则原样包装。
     */
    JsonNode normalize(JsonNode root) {
        ObjectNode out = objectMapper.createObjectNode();
        ArrayNode points = out.putArray("samplePoints");
        if (root == null || root.isNull()) {
            return out;
        }
        if (root.has("samplePoints") && root.get("samplePoints").isArray()) {
            root.get("samplePoints").forEach(points::add);
            return out;
        }
        JsonNode group = root.get("group");
        if (group != null && group.isArray()) {
            for (JsonNode g : group) {
                JsonNode sampleSet = g.get("sampleSet");
                if (sampleSet == null || !sampleSet.isArray()) {
                    continue;
                }
                for (JsonNode set : sampleSet) {
                    JsonNode samplePoints = set.get("samplePoints");
                    if (samplePoints != null && samplePoints.isArray()) {
                        samplePoints.forEach(points::add);
                    }
                }
            }
        }
        return out;
    }

    private static String trimSlash(String base) {
        if (!StringUtils.hasText(base)) {
            return "";
        }
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }
}

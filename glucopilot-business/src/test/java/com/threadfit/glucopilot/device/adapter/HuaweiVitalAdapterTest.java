package com.threadfit.glucopilot.device.adapter;

import com.threadfit.glucopilot.device.adapter.support.VitalMetricTypes;
import com.threadfit.glucopilot.device.model.UnifiedVitalSample;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HuaweiVitalAdapterTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final HuaweiVitalAdapter adapter = new HuaweiVitalAdapter();

    @Test
    void emptyPayloadReturnsEmpty() {
        assertTrue(adapter.adapt(null).isEmpty());
        assertTrue(adapter.adapt(mapper.createObjectNode()).isEmpty());
    }

    @Test
    void parsesKnownMetricsAndSkipsIncomplete() {
        ObjectNode root = mapper.createObjectNode();
        ArrayNode vitals = root.putArray("vitals");
        vitals.addObject()
                .put("metricType", "BP")
                .put("recordedAt", "2026-12-03T08:00:00")
                .put("externalId", "bp-1")
                .put("systolic", 120)
                .put("diastolic", 80);
        vitals.addObject()
                .put("metricType", "HR")
                .put("recordedAt", "2026-12-03T08:05:00")
                .put("externalId", "hr-1")
                .put("hrBpm", 72);
        vitals.addObject()
                .put("metricType", "BP")
                .put("recordedAt", "2026-12-03T09:00:00")
                .put("systolic", 118); // incomplete diastolic → skip
        vitals.addObject()
                .put("metricType", "UNKNOWN")
                .put("recordedAt", "2026-12-03T10:00:00");

        List<UnifiedVitalSample> samples = adapter.adapt(root);
        assertEquals(2, samples.size());
        assertEquals(VitalMetricTypes.BP, samples.get(0).metricType());
        assertEquals(new BigDecimal("120"), samples.get(0).systolic());
        assertEquals(VitalMetricTypes.HR, samples.get(1).metricType());
        assertEquals(new BigDecimal("72"), samples.get(1).hrBpm());
    }
}

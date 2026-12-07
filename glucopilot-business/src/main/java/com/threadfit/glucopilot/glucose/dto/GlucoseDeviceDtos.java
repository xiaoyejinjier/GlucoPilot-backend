package com.threadfit.glucopilot.glucose.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class GlucoseDeviceDtos {

    private GlucoseDeviceDtos() {
    }

    @Data
    @Builder
    public static class DeviceDayResponse {
        private LocalDate date;
        private String selectedDeviceId;
        /** LATEST=glucose_record；DEVICE_SYNC=device_sync_sample */
        private String source;
        private List<DeviceOption> deviceOptions;
        private List<DeviceDayNode> nodes;
        private DeviceDayOverview overview;
    }

    @Data
    @Builder
    public static class DeviceOption {
        private String deviceId;
        private String deviceName;
        private String deviceCategory;
    }

    @Data
    @Builder
    public static class DeviceDayNode {
        private String nodeCode;
        private BigDecimal glucoseValue;
        private LocalDateTime recordedAt;
    }

    @Data
    @Builder
    public static class DeviceDayOverview {
        private Integer completed;
        private BigDecimal avg;
    }
}

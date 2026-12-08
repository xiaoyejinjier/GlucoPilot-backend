package com.threadfit.glucopilot.device.dto;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.List;

public final class VitalDtos {

    private VitalDtos() {
    }

    /** 当天指标曲线，供记录页轮播；每项只使用一台设备的真实测量点。 */
    public record TrendResponse(LocalDate date, String selectedDeviceId, List<MetricTrend> metrics) {
    }

    /** 指标单位、数据源与时间点；sampleCount为抽样前数量，points最多240项。 */
    public record MetricTrend(String metricType, String unit, String deviceId, String deviceName,
                              int sampleCount, List<TrendPoint> points) {
    }

    /** 实测时间及数值；secondaryValue仅血压使用，表示舒张压。 */
    public record TrendPoint(LocalDateTime recordedAt, BigDecimal value, BigDecimal secondaryValue) {
    }

    @Data
    @Builder
    public static class SummaryResponse {
        private LocalDate date;
        /** 空表示主源汇览；有值表示按该设备查看。 */
        private String selectedDeviceId;
        /** 当日有体征数据的设备，供前端切换。 */
        private List<DeviceOption> devices;
        private List<SummaryMetric> metrics;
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
    public static class SummaryMetric {
        private String metricType;
        private String displayValue;
        private String unit;
        private LocalDateTime recordedAt;
        private String deviceId;
        private String deviceName;
        private String deviceCategory;
        private Boolean isPrimary;
    }

    @Data
    @Builder
    public static class DayResponse {
        private LocalDate date;
        private String deviceCategory;
        private String selectedDeviceId;
        private DayOverview overview;
        /** 当日（及类型过滤下）可选设备，供切换；不随 selectedDeviceId 收缩。 */
        private List<DeviceOption> deviceOptions;
        private List<DayDevice> devices;
    }

    @Data
    @Builder
    public static class DayOverview {
        private Integer deviceCount;
        private Integer sampleCount;
        private Integer metricKinds;
    }

    @Data
    @Builder
    public static class DayDevice {
        private String deviceId;
        private String deviceName;
        private String deviceCategory;
        private String provider;
        private List<DayField> fields;
    }

    @Data
    @Builder
    public static class DayField {
        private String key;
        private String label;
        private String value;
        private String unit;
    }
}

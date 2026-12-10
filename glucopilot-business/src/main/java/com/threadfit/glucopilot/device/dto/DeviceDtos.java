package com.threadfit.glucopilot.device.dto;

import tools.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public final class DeviceDtos {

    private DeviceDtos() {
    }

    @Data
    public static class SyncRequest {
        /** MOCK / HUAWEI / HEALTH_CONNECT / APPLE_HEALTH / NIGHTSCOUT */
        @NotBlank
        private String provider;
        /** 可选：传入时校验归属当前用户且设备启用，成功后刷新 last_sync_at */
        private String deviceSn;
        /** 厂商原始报文；由对应适配器解析 */
        @NotNull
        private JsonNode payload;
    }

    @Data
    @Builder
    public static class SyncResultItem {
        private String nodeCode;
        private String recordId;
        private Boolean created;
    }

    @Data
    @Builder
    public static class SyncResponse {
        private String provider;
        private List<SyncResultItem> items;
        /** 绑定设备同步时写入的流水 ID，可空 */
        private String syncLogId;
        /** payload.vitals 入库计数；无体征时为 0 */
        private Integer vitalSampleCount;
        private Integer vitalCreatedCount;
    }

    /** C 端设备列表项（已归属当前用户）。 */
    @Data
    @Builder
    public static class DeviceItem {
        private String id;
        private String deviceSn;
        private String deviceName;
        private String provider;
        /** CGM/BGM/PUMP/PEN/BAND/WATCH/RING/HUB/SCALE/BP/OXIMETER/OTHER，可空 */
        private String deviceCategory;
        /** 型号，可空 */
        private String deviceModel;
        private Integer deviceStatus;
        private LocalDateTime lastSyncAt;
        /** 恒为 true：表示归属当前用户 */
        private Boolean bound;
        /** 是否已关联有效厂商云授权（首期仅 HUAWEI） */
        private Boolean cloudLinked;
    }

    @Data
    @Builder
    public static class HuaweiAuthorizeUrlResponse {
        private String authorizeUrl;
        private String state;
    }

    @Data
    @Builder
    public static class CloudAuthStatus {
        private Boolean linked;
        private LocalDateTime expiresAt;
        private String scopes;
    }

    @Data
    public static class CloudPullRequest {
        /** 可选；为空则拉取当前用户全部已授权华为设备 */
        private Long deviceId;
    }

    @Data
    @Builder
    public static class CloudPullDeviceSummary {
        private String deviceId;
        private String provider;
        private Integer itemCount;
        private Integer vitalSampleCount;
        private Integer vitalCreatedCount;
    }

    @Data
    @Builder
    public static class CloudPullResponse {
        private String provider;
        private List<SyncResultItem> items;
        private List<CloudPullDeviceSummary> devices;
        /** 本轮体征样本条数（只增字段，无则为 0） */
        private Integer vitalSampleCount;
        /** 本轮新写入体征条数（只增字段，无则为 0） */
        private Integer vitalCreatedCount;
    }

    @Data
    @Builder
    public static class VitalSyncSamplePoint {
        private String metricType;
        private LocalDateTime recordedAt;
        private String displayValue;
        private String unit;
        private BigDecimal systolic;
        private BigDecimal diastolic;
        private BigDecimal hrBpm;
        private BigDecimal spo2Pct;
        private BigDecimal weightKg;
        private BigDecimal bmi;
        private BigDecimal bodyFatPct;
        private Integer sleepTotalMin;
    }

    @Data
    @Builder
    public static class VitalSyncSamplesResponse {
        private LocalDateTime syncedAt;
        private Integer sampleCount;
        private List<VitalSyncSamplePoint> points;
    }

    /** 自助绑定：SN + provider，名称/类型/型号可选。 */
    @Data
    public static class BindRequest {
        @NotBlank
        @Size(max = 64)
        private String deviceSn;
        @NotBlank
        @Size(max = 32)
        private String provider;
        @Size(max = 64)
        private String deviceName;
        @Size(max = 32)
        private String deviceCategory;
        @Size(max = 64)
        private String deviceModel;
    }

    /** 解绑可选删史；缺省 deleteHistory=false。 */
    @Data
    public static class UnbindRequest {
        private Boolean deleteHistory;
    }

    /** 清除设备可归因历史的删除计数（含可归因设备源九时段血糖）。 */
    @Data
    @Builder
    public static class HistoryClearResponse {
        private int vitalDeleted;
        private int vitalSampleDeleted;
        private int glucoseSampleDeleted;
        private int syncLogDeleted;
        /** 软删的设备源 glucose_record 条数。 */
        private int glucoseRecordDeleted;
    }

    /** 设备同步流水（近 N 次）。 */
    @Data
    @Builder
    public static class SyncLogItem {
        private String id;
        private String provider;
        private Integer sampleCount;
        private Integer createdCount;
        private String remark;
        /** 同步时间，对应 gmt_create */
        private LocalDateTime syncedAt;
    }

    /** 某次同步的血糖样本点（device_sync_sample）。 */
    @Data
    @Builder
    public static class SyncSamplePoint {
        private LocalDateTime recordedAt;
        private String nodeCode;
        private BigDecimal glucoseValue;
    }

    /** 某次同步样本快照（只读曲线）。 */
    @Data
    @Builder
    public static class SyncSamplesResponse {
        private LocalDateTime syncedAt;
        private Integer sampleCount;
        private List<SyncSamplePoint> points;
    }
}

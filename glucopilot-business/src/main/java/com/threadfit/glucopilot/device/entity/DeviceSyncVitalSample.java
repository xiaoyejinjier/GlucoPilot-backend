package com.threadfit.glucopilot.device.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("device_sync_vital_sample")
public class DeviceSyncVitalSample extends BaseEntity {

    private Long syncLogId;
    private Long userId;
    private Long deviceId;
    private String metricType;
    private LocalDateTime recordedAt;
    private BigDecimal systolic;
    private BigDecimal diastolic;
    private BigDecimal hrBpm;
    private BigDecimal spo2Pct;
    private BigDecimal weightKg;
    private BigDecimal bmi;
    private BigDecimal bodyFatPct;
    private Integer sleepTotalMin;
    private Integer sleepDeepMin;
    private Integer sleepRemMin;
    private Integer sleepLightMin;
    private Integer sleepAwakeMin;
}

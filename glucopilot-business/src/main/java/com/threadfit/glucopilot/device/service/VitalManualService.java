package com.threadfit.glucopilot.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.device.adapter.support.VitalMetricTypes;
import com.threadfit.glucopilot.device.dto.VitalDtos;
import com.threadfit.glucopilot.device.entity.HealthVitalRecord;
import com.threadfit.glucopilot.device.mapper.HealthVitalRecordMapper;
import com.threadfit.glucopilot.device.model.UnifiedVitalSample;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/** 本人手填体征：写入 health_vital_record，provider=MANUAL，不写同步快照。 */
@Service
@RequiredArgsConstructor
public class VitalManualService {

    public static final String PROVIDER_MANUAL = "MANUAL";
    public static final String DEVICE_NAME_MANUAL = "手动录入";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int MAX_FUTURE_SECONDS = 120;
    private static final int MAX_PAST_DAYS = 366;

    private final VitalIngestService vitalIngestService;
    private final HealthVitalRecordMapper healthVitalRecordMapper;

    @Transactional
    public VitalDtos.SummaryMetric create(Long userId, VitalDtos.CreateRequest request, String idempotencyKey) {
        if (request == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求不能为空");
        }
        String metric = VitalMetricTypes.normalize(request.metricType());
        LocalDateTime recordedAt = requireRecordedAt(request.recordedAt());
        LocalDate recordDate = recordedAt.toLocalDate();
        String clientKey = firstNonBlank(request.clientRequestId(), idempotencyKey);
        String externalId = resolveExternalId(userId, metric, clientKey);

        HealthVitalRecord existing = findByExternalId(userId, metric, externalId);
        if (existing != null) {
            return toSummaryMetric(existing);
        }

        UnifiedVitalSample sample = buildSample(metric, recordDate, recordedAt, externalId, request);
        if (!sample.hasCompletePrimaryFields()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请填写完整的" + metricLabel(metric) + "数值");
        }
        validateRanges(metric, sample);
        vitalIngestService.ingest(userId, null, PROVIDER_MANUAL, List.of(sample), null);
        HealthVitalRecord saved = findByExternalId(userId, metric, externalId);
        if (saved == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "体征保存失败，请稍后重试");
        }
        return toSummaryMetric(saved);
    }

    private static LocalDateTime requireRecordedAt(LocalDateTime recordedAt) {
        if (recordedAt == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "recordedAt 不能为空");
        }
        LocalDateTime now = LocalDateTime.now(ZONE);
        if (recordedAt.isAfter(now.plusSeconds(MAX_FUTURE_SECONDS))) {
            throw new BizException(ErrorCode.BAD_REQUEST, "测量时间不能晚于当前时间");
        }
        if (recordedAt.isBefore(now.toLocalDate().minusDays(MAX_PAST_DAYS).atStartOfDay())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "测量时间不能早于一年前");
        }
        return recordedAt;
    }

    private static String resolveExternalId(Long userId, String metric, String clientRequestId) {
        if (StringUtils.hasText(clientRequestId)) {
            String key = clientRequestId.trim();
            if (key.length() > 96) {
                throw new BizException(ErrorCode.BAD_REQUEST, "clientRequestId 过长");
            }
            return "manual:" + key;
        }
        return "manual:" + userId + ":" + metric + ":" + UUID.randomUUID();
    }

    private HealthVitalRecord findByExternalId(Long userId, String metric, String externalId) {
        return healthVitalRecordMapper.selectOne(new LambdaQueryWrapper<HealthVitalRecord>()
                .eq(HealthVitalRecord::getUserId, userId)
                .eq(HealthVitalRecord::getMetricType, metric)
                .eq(HealthVitalRecord::getExternalId, externalId)
                .last("LIMIT 1"));
    }

    private static UnifiedVitalSample buildSample(
            String metric,
            LocalDate recordDate,
            LocalDateTime recordedAt,
            String externalId,
            VitalDtos.CreateRequest request) {
        return switch (metric) {
            case VitalMetricTypes.BP -> new UnifiedVitalSample(
                    metric, recordDate, recordedAt, externalId,
                    request.systolic(), request.diastolic(),
                    null, null, null, null, null, null, null, null, null, null);
            case VitalMetricTypes.HR -> new UnifiedVitalSample(
                    metric, recordDate, recordedAt, externalId,
                    null, null, request.hrBpm(),
                    null, null, null, null, null, null, null, null, null);
            case VitalMetricTypes.SPO2 -> new UnifiedVitalSample(
                    metric, recordDate, recordedAt, externalId,
                    null, null, null, request.spo2Pct(),
                    null, null, null, null, null, null, null, null);
            case VitalMetricTypes.WEIGHT -> new UnifiedVitalSample(
                    metric, recordDate, recordedAt, externalId,
                    null, null, null, null,
                    request.weightKg(), request.bmi(), request.bodyFatPct(),
                    null, null, null, null, null);
            case VitalMetricTypes.SLEEP -> new UnifiedVitalSample(
                    metric, recordDate, recordedAt, externalId,
                    null, null, null, null, null, null, null,
                    request.sleepTotalMin(), request.sleepDeepMin(),
                    request.sleepRemMin(), request.sleepLightMin(), request.sleepAwakeMin());
            default -> throw new BizException(ErrorCode.BAD_REQUEST, "不支持的 metricType");
        };
    }

    private static void validateRanges(String metric, UnifiedVitalSample sample) {
        switch (metric) {
            case VitalMetricTypes.BP -> {
                requireRange(sample.systolic(), 60, 250, "收缩压");
                requireRange(sample.diastolic(), 30, 150, "舒张压");
                if (sample.systolic().compareTo(sample.diastolic()) <= 0) {
                    throw new BizException(ErrorCode.BAD_REQUEST, "收缩压须大于舒张压");
                }
            }
            case VitalMetricTypes.HR -> requireRange(sample.hrBpm(), 30, 220, "心率");
            case VitalMetricTypes.SPO2 -> requireRange(sample.spo2Pct(), 70, 100, "血氧");
            case VitalMetricTypes.WEIGHT -> {
                requireRange(sample.weightKg(), 20, 300, "体重");
                if (sample.bmi() != null) {
                    requireRange(sample.bmi(), 10, 60, "BMI");
                }
                if (sample.bodyFatPct() != null) {
                    requireRange(sample.bodyFatPct(), 1, 70, "体脂率");
                }
            }
            case VitalMetricTypes.SLEEP -> {
                requireIntRange(sample.sleepTotalMin(), 30, 1440, "睡眠总时长");
                requireOptionalInt(sample.sleepDeepMin(), 0, 1440, "深睡");
                requireOptionalInt(sample.sleepRemMin(), 0, 1440, "REM");
                requireOptionalInt(sample.sleepLightMin(), 0, 1440, "浅睡");
                requireOptionalInt(sample.sleepAwakeMin(), 0, 1440, "清醒");
            }
            default -> {
            }
        }
    }

    private static void requireRange(BigDecimal value, double min, double max, String label) {
        if (value == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, label + "不能为空");
        }
        double n = value.doubleValue();
        if (n < min || n > max) {
            throw new BizException(ErrorCode.BAD_REQUEST, label + "超出合理范围");
        }
    }

    private static void requireIntRange(Integer value, int min, int max, String label) {
        if (value == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, label + "不能为空");
        }
        if (value < min || value > max) {
            throw new BizException(ErrorCode.BAD_REQUEST, label + "超出合理范围");
        }
    }

    private static void requireOptionalInt(Integer value, int min, int max, String label) {
        if (value == null) {
            return;
        }
        if (value < min || value > max) {
            throw new BizException(ErrorCode.BAD_REQUEST, label + "超出合理范围");
        }
    }

    private static String metricLabel(String metric) {
        return switch (metric) {
            case VitalMetricTypes.BP -> "血压";
            case VitalMetricTypes.HR -> "心率";
            case VitalMetricTypes.SPO2 -> "血氧";
            case VitalMetricTypes.WEIGHT -> "体重";
            case VitalMetricTypes.SLEEP -> "睡眠";
            default -> metric;
        };
    }

    private static String firstNonBlank(String a, String b) {
        if (StringUtils.hasText(a)) {
            return a.trim();
        }
        if (StringUtils.hasText(b)) {
            return b.trim();
        }
        return null;
    }

    static VitalDtos.SummaryMetric toSummaryMetric(HealthVitalRecord row) {
        Display d = displayOf(row);
        return VitalDtos.SummaryMetric.builder()
                .metricType(row.getMetricType())
                .displayValue(d.value())
                .unit(d.unit())
                .recordedAt(row.getRecordedAt())
                .deviceId(null)
                .deviceName(DEVICE_NAME_MANUAL)
                .deviceCategory(null)
                .isPrimary(Integer.valueOf(1).equals(row.getIsPrimary()))
                .build();
    }

    private record Display(String value, String unit) {
    }

    private static Display displayOf(HealthVitalRecord row) {
        return switch (row.getMetricType()) {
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
        return BigDecimal.valueOf(minutes)
                .divide(BigDecimal.valueOf(60), 1, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString();
    }
}

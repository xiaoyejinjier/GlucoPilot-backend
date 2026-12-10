package com.threadfit.glucopilot.device.service;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.device.dto.VitalDtos;
import com.threadfit.glucopilot.device.entity.HealthVitalRecord;
import com.threadfit.glucopilot.device.entity.UserDevice;
import com.threadfit.glucopilot.device.mapper.HealthVitalRecordMapper;
import com.threadfit.glucopilot.device.mapper.UserDeviceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 为折线图提供实际测量点；单日保留日内点，区间按日聚合，不生成预测数据。 */
@Service
@RequiredArgsConstructor
public class VitalTrendService {

    private static final List<String> METRICS = List.of("HR", "SLEEP", "SPO2", "BP", "WEIGHT");
    private static final int MAX_POINTS = 240;
    private static final int MAX_RANGE_DAYS = 7;

    private final HealthVitalRecordMapper records;
    private final UserDeviceMapper devices;

    /** 兼容单日调用。 */
    public VitalDtos.TrendResponse trends(Long userId, LocalDate date, Long deviceId) {
        return trends(userId, date, null, null, deviceId);
    }

    /**
     * 查询趋势。要么传 date（单日），要么成对 startDate/endDate（按日聚合，最多 7 天）。
     */
    public VitalDtos.TrendResponse trends(
            Long userId, LocalDate date, LocalDate startDate, LocalDate endDate, Long deviceId) {
        boolean hasDate = date != null;
        boolean hasRange = startDate != null || endDate != null;
        if (hasDate && hasRange) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请只使用 date 或 startDate/endDate");
        }
        if (!hasDate && !hasRange) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请查询有效日期和设备");
        }
        if (hasRange && (startDate == null || endDate == null)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "startDate 与 endDate 须成对传入");
        }
        if (deviceId != null && deviceId <= 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请查询有效日期和设备");
        }

        LocalDate from;
        LocalDate to;
        boolean dailyAgg;
        if (hasDate) {
            if (date.isAfter(LocalDate.now())) {
                throw new BizException(ErrorCode.BAD_REQUEST, "请查询有效日期和设备");
            }
            from = date;
            to = date;
            dailyAgg = false;
        } else {
            if (startDate.isAfter(endDate) || endDate.isAfter(LocalDate.now())) {
                throw new BizException(ErrorCode.BAD_REQUEST, "请查询有效日期区间");
            }
            long days = endDate.toEpochDay() - startDate.toEpochDay() + 1;
            if (days > MAX_RANGE_DAYS) {
                throw new BizException(ErrorCode.BAD_REQUEST, "日期区间最多 7 天");
            }
            from = startDate;
            to = endDate;
            dailyAgg = true;
        }

        if (deviceId != null) {
            UserDevice device = devices.selectById(deviceId);
            if (device == null || !Objects.equals(device.getUserId(), userId)) {
                throw new BizException(ErrorCode.NOT_FOUND, "设备不存在");
            }
        }

        LocalDateTime windowStart = from.atStartOfDay();
        LocalDateTime windowEnd = to.plusDays(1).atStartOfDay();
        List<HealthVitalRecord> rows = records.selectTrendSamples(
                userId, from, to, windowStart, windowEnd, deviceId
        );
        List<Long> ids = rows.stream().map(HealthVitalRecord::getDeviceId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, UserDevice> deviceMap = ids.isEmpty() ? Map.of() : devices.selectBatchIds(ids).stream()
                .filter(device -> Objects.equals(device.getUserId(), userId))
                .collect(Collectors.toMap(UserDevice::getId, Function.identity()));

        List<VitalDtos.MetricTrend> metrics = new ArrayList<>();
        for (String type : METRICS) {
            List<HealthVitalRecord> samples = rows.stream()
                    .filter(row -> type.equals(row.getMetricType()) && row.getRecordedAt() != null)
                    .filter(row -> valueOf(row) != null)
                    .sorted(Comparator.comparing(HealthVitalRecord::getRecordedAt)
                            .thenComparing(HealthVitalRecord::getId, Comparator.nullsFirst(Long::compareTo)))
                    .toList();
            if (dailyAgg) {
                metrics.add(buildDailyMetric(type, samples, deviceId, deviceMap));
            } else {
                metrics.add(buildIntradayMetric(type, samples, deviceId, deviceMap));
            }
        }

        String selected = deviceId == null ? null : deviceId.toString();
        LocalDate responseDate = to;
        LocalDate responseStart = dailyAgg ? from : null;
        LocalDate responseEnd = dailyAgg ? to : null;
        return new VitalDtos.TrendResponse(responseDate, responseStart, responseEnd, selected, metrics);
    }

    private VitalDtos.MetricTrend buildIntradayMetric(
            String type, List<HealthVitalRecord> samples, Long deviceId, Map<Long, UserDevice> deviceMap) {
        HealthVitalRecord source = samples.stream().filter(row -> Integer.valueOf(1).equals(row.getIsPrimary()))
                .reduce((previous, latest) -> latest).orElse(samples.isEmpty() ? null : samples.getLast());
        Long sourceId = source == null ? deviceId : source.getDeviceId();
        List<VitalDtos.TrendPoint> points = samples.stream()
                .filter(row -> Objects.equals(sourceId, row.getDeviceId()))
                .map(row -> new VitalDtos.TrendPoint(row.getRecordedAt(), valueOf(row),
                        "BP".equals(type) ? row.getDiastolic() : null))
                .toList();
        UserDevice device = sourceId == null ? null : deviceMap.get(sourceId);
        return new VitalDtos.MetricTrend(type, unitOf(type), sourceId == null ? null : sourceId.toString(),
                device == null ? null : device.getDeviceName(), points.size(), sample(points));
    }

    /** 区间按日聚合：每天取主源设备上的主源优先/最新一点，recordedAt 为当日 00:00。 */
    private VitalDtos.MetricTrend buildDailyMetric(
            String type, List<HealthVitalRecord> samples, Long deviceId, Map<Long, UserDevice> deviceMap) {
        Map<LocalDate, List<HealthVitalRecord>> byDay = new LinkedHashMap<>();
        for (HealthVitalRecord row : samples) {
            LocalDate day = row.getRecordDate() != null ? row.getRecordDate() : row.getRecordedAt().toLocalDate();
            byDay.computeIfAbsent(day, key -> new ArrayList<>()).add(row);
        }
        List<VitalDtos.TrendPoint> points = new ArrayList<>();
        Long lastSourceId = deviceId;
        for (Map.Entry<LocalDate, List<HealthVitalRecord>> entry : byDay.entrySet()) {
            List<HealthVitalRecord> daySamples = entry.getValue().stream()
                    .sorted(Comparator.comparing(HealthVitalRecord::getRecordedAt)
                            .thenComparing(HealthVitalRecord::getId, Comparator.nullsFirst(Long::compareTo)))
                    .toList();
            HealthVitalRecord source = daySamples.stream()
                    .filter(row -> Integer.valueOf(1).equals(row.getIsPrimary()))
                    .reduce((previous, latest) -> latest)
                    .orElse(daySamples.isEmpty() ? null : daySamples.getLast());
            if (source == null) continue;
            Long sourceId = source.getDeviceId();
            lastSourceId = sourceId;
            HealthVitalRecord pick = daySamples.stream()
                    .filter(row -> Objects.equals(sourceId, row.getDeviceId()))
                    .reduce((previous, latest) -> latest)
                    .orElse(source);
            points.add(new VitalDtos.TrendPoint(
                    entry.getKey().atStartOfDay(),
                    valueOf(pick),
                    "BP".equals(type) ? pick.getDiastolic() : null
            ));
        }
        UserDevice device = lastSourceId == null ? null : deviceMap.get(lastSourceId);
        return new VitalDtos.MetricTrend(
                type,
                unitOf(type),
                lastSourceId == null ? null : lastSourceId.toString(),
                device == null ? null : device.getDeviceName(),
                points.size(),
                points
        );
    }

    /** 保留首尾和等距真实点，控制移动端绘制成本；不插值、不把缺失数据补成0。 */
    private static List<VitalDtos.TrendPoint> sample(List<VitalDtos.TrendPoint> points) {
        if (points.size() <= MAX_POINTS) {
            return points;
        }
        List<VitalDtos.TrendPoint> selected = new ArrayList<>(MAX_POINTS);
        for (int i = 0; i < MAX_POINTS; i++) {
            selected.add(points.get((int) ((long) i * (points.size() - 1) / (MAX_POINTS - 1))));
        }
        return selected;
    }

    /** 统一前端单位：睡眠由分钟换成小时，其余沿用入库单位。 */
    private static BigDecimal valueOf(HealthVitalRecord row) {
        return switch (row.getMetricType()) {
            case "HR" -> row.getHrBpm();
            case "SPO2" -> row.getSpo2Pct();
            case "BP" -> row.getSystolic();
            case "WEIGHT" -> row.getWeightKg();
            case "SLEEP" -> row.getSleepTotalMin() == null ? null
                    : BigDecimal.valueOf(row.getSleepTotalMin()).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
            default -> null;
        };
    }

    /** 指标单位与趋势值保持一致，供客户端标题及纵轴展示。 */
    private static String unitOf(String type) {
        return switch (type) {
            case "HR" -> "bpm";
            case "SLEEP" -> "h";
            case "SPO2" -> "%";
            case "BP" -> "mmHg";
            default -> "kg";
        };
    }
}

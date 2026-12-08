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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 为当天折线图提供实际测量点，负责设备归属、主源选择和有限点数抽样，不生成预测数据。 */
@Service
@RequiredArgsConstructor
public class VitalTrendService {

    private static final List<String> METRICS = List.of("HR", "SLEEP", "SPO2", "BP", "WEIGHT");
    private static final int MAX_POINTS = 240;

    private final HealthVitalRecordMapper records;
    private final UserDeviceMapper devices;

    /** 查询指定日期；设备参数为空时，每种指标分别选主源设备，曲线不跨设备拼接。 */
    public VitalDtos.TrendResponse trends(Long userId, LocalDate date, Long deviceId) {
        if (date == null || date.isAfter(LocalDate.now()) || (deviceId != null && deviceId <= 0)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请查询有效日期和设备");
        }
        if (deviceId != null) {
            UserDevice device = devices.selectById(deviceId);
            if (device == null || !Objects.equals(device.getUserId(), userId)) {
                throw new BizException(ErrorCode.NOT_FOUND, "设备不存在");
            }
        }
        List<HealthVitalRecord> rows = records.selectTrendSamples(
                userId, date, date.atStartOfDay(), date.plusDays(1).atStartOfDay(), deviceId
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
            HealthVitalRecord source = samples.stream().filter(row -> Integer.valueOf(1).equals(row.getIsPrimary()))
                    .reduce((previous, latest) -> latest).orElse(samples.isEmpty() ? null : samples.getLast());
            Long sourceId = source == null ? deviceId : source.getDeviceId();
            List<VitalDtos.TrendPoint> points = samples.stream()
                    .filter(row -> Objects.equals(sourceId, row.getDeviceId()))
                    .map(row -> new VitalDtos.TrendPoint(row.getRecordedAt(), valueOf(row),
                            "BP".equals(type) ? row.getDiastolic() : null))
                    .toList();
            UserDevice device = sourceId == null ? null : deviceMap.get(sourceId);
            metrics.add(new VitalDtos.MetricTrend(type, unitOf(type), sourceId == null ? null : sourceId.toString(),
                    device == null ? null : device.getDeviceName(), points.size(), sample(points)));
        }
        return new VitalDtos.TrendResponse(date, deviceId == null ? null : deviceId.toString(), metrics);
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

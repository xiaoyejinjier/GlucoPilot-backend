package com.threadfit.glucopilot.glucose.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.device.adapter.support.DeviceCategories;
import com.threadfit.glucopilot.device.entity.DeviceSyncSample;
import com.threadfit.glucopilot.device.entity.UserDevice;
import com.threadfit.glucopilot.device.mapper.DeviceSyncSampleMapper;
import com.threadfit.glucopilot.device.mapper.UserDeviceMapper;
import com.threadfit.glucopilot.glucose.dto.GlucoseDeviceDtos;
import com.threadfit.glucopilot.glucose.entity.GlucoseRecord;
import com.threadfit.glucopilot.glucose.record.service.GlucoseRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 统计页血糖按设备查看：主表仍是最新覆盖；按设备读 {@code device_sync_sample}。
 */
@Service
@RequiredArgsConstructor
public class GlucoseDeviceQueryService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String SOURCE_LATEST = "LATEST";
    private static final String SOURCE_DEVICE = "DEVICE_SYNC";
    private static final Set<String> GLUCOSE_CATEGORIES = Set.of(
            DeviceCategories.CGM, DeviceCategories.BGM, DeviceCategories.PUMP, DeviceCategories.PEN);

    private final DeviceSyncSampleMapper deviceSyncSampleMapper;
    private final UserDeviceMapper userDeviceMapper;
    private final GlucoseRecordService glucoseRecordService;

    public GlucoseDeviceDtos.DeviceDayResponse deviceDay(Long userId, LocalDate date, Long deviceId) {
        if (date == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "date 不能为空");
        }
        List<DeviceSyncSample> daySamples = listSamples(userId, null, date, date);
        List<GlucoseDeviceDtos.DeviceOption> options = buildOptions(daySamples);
        Long effective = resolveSelectedDeviceId(options, deviceId);

        List<GlucoseDeviceDtos.DeviceDayNode> nodes;
        String source;
        if (effective == null) {
            source = SOURCE_LATEST;
            nodes = glucoseRecordService.listRange(userId, date, date).stream()
                    .sorted(Comparator.comparing(GlucoseRecord::getNodeCode, Comparator.nullsLast(String::compareTo)))
                    .map(r -> GlucoseDeviceDtos.DeviceDayNode.builder()
                            .nodeCode(r.getNodeCode())
                            .glucoseValue(r.getGlucoseValue())
                            .recordedAt(r.getRecordedAt())
                            .build())
                    .toList();
        } else {
            source = SOURCE_DEVICE;
            nodes = latestNodesForDevice(daySamples, effective);
        }

        List<BigDecimal> values = nodes.stream()
                .map(GlucoseDeviceDtos.DeviceDayNode::getGlucoseValue)
                .filter(Objects::nonNull)
                .toList();
        BigDecimal avg = values.isEmpty()
                ? null
                : values.stream()
                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                        .divide(BigDecimal.valueOf(values.size()), 1, RoundingMode.HALF_UP);

        return GlucoseDeviceDtos.DeviceDayResponse.builder()
                .date(date)
                .selectedDeviceId(effective == null ? null : String.valueOf(effective))
                .source(source)
                .deviceOptions(options)
                .nodes(nodes)
                .overview(GlucoseDeviceDtos.DeviceDayOverview.builder()
                        .completed(nodes.size())
                        .avg(avg)
                        .build())
                .build();
    }

    /**
     * 将某设备区间内快照折叠为「每日每节点最新一条」，形态对齐 {@link GlucoseRecord} 供趋势复用。
     */
    public List<GlucoseRecord> listLatestByDeviceAsRecords(
            Long userId, LocalDate from, LocalDate to, Long deviceId) {
        if (deviceId == null) {
            return glucoseRecordService.listRange(userId, from, to);
        }
        List<DeviceSyncSample> samples = listSamples(userId, deviceId, from, to);
        Map<String, DeviceSyncSample> latest = new LinkedHashMap<>();
        for (DeviceSyncSample sample : samples) {
            LocalDate day = sample.getRecordedAt().atZone(ZONE).toLocalDate();
            String key = day + "|" + sample.getNodeCode();
            DeviceSyncSample prev = latest.get(key);
            if (prev == null || isNewer(sample, prev)) {
                latest.put(key, sample);
            }
        }
        List<GlucoseRecord> rows = new ArrayList<>();
        for (DeviceSyncSample sample : latest.values()) {
            GlucoseRecord row = new GlucoseRecord();
            row.setUserId(userId);
            row.setRecordDate(sample.getRecordedAt().atZone(ZONE).toLocalDate());
            row.setNodeCode(sample.getNodeCode());
            row.setGlucoseValue(sample.getGlucoseValue());
            row.setRecordedAt(sample.getRecordedAt());
            rows.add(row);
        }
        rows.sort(Comparator
                .comparing(GlucoseRecord::getRecordDate, Comparator.nullsLast(LocalDate::compareTo))
                .thenComparing(GlucoseRecord::getNodeCode, Comparator.nullsLast(String::compareTo)));
        return rows;
    }

    public List<GlucoseDeviceDtos.DeviceOption> listDeviceOptions(Long userId, LocalDate from, LocalDate to) {
        return buildOptions(listSamples(userId, null, from, to));
    }

    private List<GlucoseDeviceDtos.DeviceDayNode> latestNodesForDevice(
            List<DeviceSyncSample> daySamples, Long deviceId) {
        Map<String, DeviceSyncSample> latest = new LinkedHashMap<>();
        for (DeviceSyncSample sample : daySamples) {
            if (!deviceId.equals(sample.getDeviceId())) {
                continue;
            }
            DeviceSyncSample prev = latest.get(sample.getNodeCode());
            if (prev == null || isNewer(sample, prev)) {
                latest.put(sample.getNodeCode(), sample);
            }
        }
        return latest.values().stream()
                .sorted(Comparator.comparing(DeviceSyncSample::getNodeCode, Comparator.nullsLast(String::compareTo)))
                .map(s -> GlucoseDeviceDtos.DeviceDayNode.builder()
                        .nodeCode(s.getNodeCode())
                        .glucoseValue(s.getGlucoseValue())
                        .recordedAt(s.getRecordedAt())
                        .build())
                .toList();
    }

    private List<DeviceSyncSample> listSamples(Long userId, Long deviceId, LocalDate from, LocalDate to) {
        LocalDateTime start = from.atStartOfDay(ZONE).toLocalDateTime();
        LocalDateTime endExclusive = to.plusDays(1).atStartOfDay(ZONE).toLocalDateTime();
        return deviceSyncSampleMapper.selectList(new LambdaQueryWrapper<DeviceSyncSample>()
                .eq(DeviceSyncSample::getUserId, userId)
                .eq(deviceId != null, DeviceSyncSample::getDeviceId, deviceId)
                .ge(DeviceSyncSample::getRecordedAt, start)
                .lt(DeviceSyncSample::getRecordedAt, endExclusive)
                .orderByDesc(DeviceSyncSample::getRecordedAt)
                .orderByDesc(DeviceSyncSample::getId));
    }

    private List<GlucoseDeviceDtos.DeviceOption> buildOptions(List<DeviceSyncSample> samples) {
        LinkedHashMap<Long, Boolean> order = new LinkedHashMap<>();
        for (DeviceSyncSample sample : samples) {
            if (sample.getDeviceId() != null) {
                order.put(sample.getDeviceId(), Boolean.TRUE);
            }
        }
        if (order.isEmpty()) {
            return List.of();
        }
        List<UserDevice> devices = userDeviceMapper.selectBatchIds(order.keySet());
        Map<Long, UserDevice> map = new HashMap<>();
        for (UserDevice d : devices) {
            map.put(d.getId(), d);
        }
        List<GlucoseDeviceDtos.DeviceOption> options = new ArrayList<>();
        for (Long id : order.keySet()) {
            UserDevice device = map.get(id);
            if (device == null) {
                continue;
            }
            String cat = device.getDeviceCategory() == null
                    ? ""
                    : device.getDeviceCategory().toUpperCase(Locale.ROOT);
            // 当日确有血糖快照的设备都可切换；优先展示血糖类，其它有快照的也保留
            options.add(GlucoseDeviceDtos.DeviceOption.builder()
                    .deviceId(String.valueOf(device.getId()))
                    .deviceName(device.getDeviceName())
                    .deviceCategory(device.getDeviceCategory())
                    .build());
        }
        options.sort(Comparator
                .comparing((GlucoseDeviceDtos.DeviceOption o) -> glucoseCategoryRank(o.getDeviceCategory()))
                .thenComparing(o -> o.getDeviceName() == null ? "" : o.getDeviceName()));
        return options;
    }

    private static int glucoseCategoryRank(String category) {
        if (category == null) {
            return 2;
        }
        String cat = category.toUpperCase(Locale.ROOT);
        if (GLUCOSE_CATEGORIES.contains(cat)) {
            return 0;
        }
        return 1;
    }

    private static Long resolveSelectedDeviceId(
            List<GlucoseDeviceDtos.DeviceOption> options, Long deviceId) {
        if (deviceId == null || options == null || options.isEmpty()) {
            return null;
        }
        String id = String.valueOf(deviceId);
        boolean ok = options.stream().anyMatch(o -> id.equals(o.getDeviceId()));
        return ok ? deviceId : null;
    }

    private static boolean isNewer(DeviceSyncSample a, DeviceSyncSample b) {
        int cmp = a.getRecordedAt().compareTo(b.getRecordedAt());
        if (cmp != 0) {
            return cmp > 0;
        }
        Long aid = a.getId() == null ? 0L : a.getId();
        Long bid = b.getId() == null ? 0L : b.getId();
        return aid > bid;
    }
}

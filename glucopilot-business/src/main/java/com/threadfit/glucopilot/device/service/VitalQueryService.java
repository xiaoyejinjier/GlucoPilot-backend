package com.threadfit.glucopilot.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.device.adapter.support.DeviceCategories;
import com.threadfit.glucopilot.device.adapter.support.VitalMetricTypes;
import com.threadfit.glucopilot.device.dto.VitalDtos;
import com.threadfit.glucopilot.device.entity.HealthVitalRecord;
import com.threadfit.glucopilot.device.entity.UserDevice;
import com.threadfit.glucopilot.device.mapper.HealthVitalRecordMapper;
import com.threadfit.glucopilot.device.mapper.UserDeviceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class VitalQueryService {

    private static final Set<String> VITAL_DEVICE_CATEGORIES = Set.of(
            DeviceCategories.WATCH,
            DeviceCategories.BAND,
            DeviceCategories.RING,
            DeviceCategories.SCALE,
            DeviceCategories.BP,
            DeviceCategories.OXIMETER,
            DeviceCategories.HUB,
            DeviceCategories.OTHER);

    private final HealthVitalRecordMapper healthVitalRecordMapper;
    private final UserDeviceMapper userDeviceMapper;

    public VitalDtos.SummaryResponse summary(Long userId, LocalDate date, Long deviceId) {
        requireDate(date);
        List<HealthVitalRecord> dayRows = healthVitalRecordMapper.selectList(new LambdaQueryWrapper<HealthVitalRecord>()
                .eq(HealthVitalRecord::getUserId, userId)
                .eq(HealthVitalRecord::getRecordDate, date)
                .orderByDesc(HealthVitalRecord::getRecordedAt)
                .orderByDesc(HealthVitalRecord::getId));
        Map<Long, UserDevice> deviceMap = loadDevices(dayRows);
        List<VitalDtos.DeviceOption> options = buildDeviceOptions(dayRows, deviceMap, null);
        Long effectiveDeviceId = resolveSelectedDeviceId(options, deviceId);

        List<HealthVitalRecord> metricRows;
        if (effectiveDeviceId == null) {
            metricRows = dayRows.stream()
                    .filter(row -> Integer.valueOf(1).equals(row.getIsPrimary()))
                    .sorted(Comparator.comparing(HealthVitalRecord::getMetricType, Comparator.nullsLast(String::compareTo)))
                    .toList();
        } else {
            metricRows = latestByMetric(dayRows.stream()
                    .filter(row -> effectiveDeviceId.equals(row.getDeviceId()))
                    .toList());
        }

        List<VitalDtos.SummaryMetric> metrics = new ArrayList<>();
        for (HealthVitalRecord row : metricRows) {
            UserDevice device = row.getDeviceId() == null ? null : deviceMap.get(row.getDeviceId());
            Display d = displayOf(row);
            boolean manual = VitalManualService.PROVIDER_MANUAL.equalsIgnoreCase(row.getProvider());
            metrics.add(VitalDtos.SummaryMetric.builder()
                    .metricType(row.getMetricType())
                    .displayValue(d.value())
                    .unit(d.unit())
                    .recordedAt(row.getRecordedAt())
                    .deviceId(row.getDeviceId() == null ? null : String.valueOf(row.getDeviceId()))
                    .deviceName(manual ? VitalManualService.DEVICE_NAME_MANUAL
                            : (device == null ? null : device.getDeviceName()))
                    .deviceCategory(device == null ? null : device.getDeviceCategory())
                    .isPrimary(Integer.valueOf(1).equals(row.getIsPrimary()))
                    .build());
        }
        return VitalDtos.SummaryResponse.builder()
                .date(date)
                .selectedDeviceId(effectiveDeviceId == null ? null : String.valueOf(effectiveDeviceId))
                .devices(options)
                .metrics(metrics)
                .build();
    }

    public VitalDtos.DayResponse day(Long userId, LocalDate date, String deviceCategory, Long deviceId) {
        requireDate(date);
        String categoryFilter = normalizeCategoryFilter(deviceCategory);
        List<HealthVitalRecord> rows = healthVitalRecordMapper.selectList(new LambdaQueryWrapper<HealthVitalRecord>()
                .eq(HealthVitalRecord::getUserId, userId)
                .eq(HealthVitalRecord::getRecordDate, date)
                .orderByDesc(HealthVitalRecord::getRecordedAt)
                .orderByDesc(HealthVitalRecord::getId));
        Map<Long, UserDevice> devices = loadDevices(rows);

        Map<Long, List<HealthVitalRecord>> byDevice = new LinkedHashMap<>();
        for (HealthVitalRecord row : rows) {
            if (row.getDeviceId() == null) {
                continue;
            }
            UserDevice device = devices.get(row.getDeviceId());
            if (device == null) {
                continue;
            }
            String cat = device.getDeviceCategory();
            if (!isVitalCategory(cat)) {
                continue;
            }
            if (categoryFilter != null && !categoryFilter.equalsIgnoreCase(cat)) {
                continue;
            }
            byDevice.computeIfAbsent(device.getId(), k -> new ArrayList<>()).add(row);
        }

        List<VitalDtos.DeviceOption> options = buildDeviceOptionsFromMap(byDevice.keySet(), devices);
        Long effectiveDeviceId = resolveSelectedDeviceId(options, deviceId);

        List<VitalDtos.DayDevice> dayDevices = new ArrayList<>();
        Set<String> metricKinds = new HashSet<>();
        int sampleCount = 0;
        for (Map.Entry<Long, List<HealthVitalRecord>> e : byDevice.entrySet()) {
            if (effectiveDeviceId != null && !effectiveDeviceId.equals(e.getKey())) {
                continue;
            }
            UserDevice device = devices.get(e.getKey());
            List<VitalDtos.DayField> fields = fieldsForDevice(device.getDeviceCategory(), e.getValue());
            sampleCount += e.getValue().size();
            e.getValue().forEach(r -> metricKinds.add(r.getMetricType()));
            dayDevices.add(VitalDtos.DayDevice.builder()
                    .deviceId(String.valueOf(device.getId()))
                    .deviceName(device.getDeviceName())
                    .deviceCategory(device.getDeviceCategory())
                    .provider(device.getProvider())
                    .fields(fields)
                    .build());
        }
        dayDevices.sort(Comparator.comparing(d -> d.getDeviceCategory() == null ? "" : d.getDeviceCategory()));

        return VitalDtos.DayResponse.builder()
                .date(date)
                .deviceCategory(categoryFilter)
                .selectedDeviceId(effectiveDeviceId == null ? null : String.valueOf(effectiveDeviceId))
                .deviceOptions(options)
                .overview(VitalDtos.DayOverview.builder()
                        .deviceCount(dayDevices.size())
                        .sampleCount(sampleCount)
                        .metricKinds(metricKinds.size())
                        .build())
                .devices(dayDevices)
                .build();
    }

    private static List<HealthVitalRecord> latestByMetric(List<HealthVitalRecord> rows) {
        Map<String, HealthVitalRecord> latest = new LinkedHashMap<>();
        for (HealthVitalRecord row : rows) {
            if (row.getMetricType() == null) {
                continue;
            }
            latest.putIfAbsent(row.getMetricType(), row);
        }
        return latest.values().stream()
                .sorted(Comparator.comparing(HealthVitalRecord::getMetricType, Comparator.nullsLast(String::compareTo)))
                .toList();
    }

    private static List<VitalDtos.DeviceOption> buildDeviceOptions(
            List<HealthVitalRecord> rows, Map<Long, UserDevice> deviceMap, String categoryFilter) {
        LinkedHashMap<Long, Boolean> order = new LinkedHashMap<>();
        for (HealthVitalRecord row : rows) {
            if (row.getDeviceId() == null) {
                continue;
            }
            UserDevice device = deviceMap.get(row.getDeviceId());
            if (device == null || !isVitalCategory(device.getDeviceCategory())) {
                continue;
            }
            if (categoryFilter != null && !categoryFilter.equalsIgnoreCase(device.getDeviceCategory())) {
                continue;
            }
            order.put(row.getDeviceId(), Boolean.TRUE);
        }
        return buildDeviceOptionsFromMap(order.keySet(), deviceMap);
    }

    private static List<VitalDtos.DeviceOption> buildDeviceOptionsFromMap(
            Set<Long> deviceIds, Map<Long, UserDevice> deviceMap) {
        List<VitalDtos.DeviceOption> options = new ArrayList<>();
        for (Long id : deviceIds) {
            UserDevice device = deviceMap.get(id);
            if (device == null) {
                continue;
            }
            options.add(VitalDtos.DeviceOption.builder()
                    .deviceId(String.valueOf(device.getId()))
                    .deviceName(device.getDeviceName())
                    .deviceCategory(device.getDeviceCategory())
                    .build());
        }
        options.sort(Comparator
                .comparing((VitalDtos.DeviceOption o) -> o.getDeviceCategory() == null ? "" : o.getDeviceCategory())
                .thenComparing(o -> o.getDeviceName() == null ? "" : o.getDeviceName()));
        return options;
    }

    /** 所选设备不在当日可选列表时回退到汇览/全部，避免切日或切类型时报错。 */
    private static Long resolveSelectedDeviceId(List<VitalDtos.DeviceOption> options, Long deviceId) {
        if (deviceId == null || options == null || options.isEmpty()) {
            return null;
        }
        String id = String.valueOf(deviceId);
        boolean ok = options.stream().anyMatch(o -> id.equals(o.getDeviceId()));
        return ok ? deviceId : null;
    }

    private Map<Long, UserDevice> loadDevices(List<HealthVitalRecord> rows) {
        Set<Long> ids = rows.stream()
                .map(HealthVitalRecord::getDeviceId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<UserDevice> list = userDeviceMapper.selectBatchIds(ids);
        Map<Long, UserDevice> map = new HashMap<>();
        for (UserDevice d : list) {
            map.put(d.getId(), d);
        }
        return map;
    }

    private static List<VitalDtos.DayField> fieldsForDevice(String category, List<HealthVitalRecord> rows) {
        Map<String, HealthVitalRecord> latestByMetric = new LinkedHashMap<>();
        for (HealthVitalRecord row : rows) {
            latestByMetric.putIfAbsent(row.getMetricType(), row);
        }
        String cat = category == null ? "" : category.toUpperCase(Locale.ROOT);
        List<VitalDtos.DayField> fields = new ArrayList<>();
        if (DeviceCategories.SCALE.equals(cat)) {
            addMetricFields(fields, latestByMetric.get(VitalMetricTypes.WEIGHT));
        } else if (DeviceCategories.BP.equals(cat)) {
            addMetricFields(fields, latestByMetric.get(VitalMetricTypes.BP));
        } else if (DeviceCategories.OXIMETER.equals(cat)) {
            addMetricFields(fields, latestByMetric.get(VitalMetricTypes.SPO2));
        } else {
            addMetricFields(fields, latestByMetric.get(VitalMetricTypes.BP));
            addMetricFields(fields, latestByMetric.get(VitalMetricTypes.HR));
            addMetricFields(fields, latestByMetric.get(VitalMetricTypes.SPO2));
            addMetricFields(fields, latestByMetric.get(VitalMetricTypes.SLEEP));
            addMetricFields(fields, latestByMetric.get(VitalMetricTypes.WEIGHT));
        }
        return fields;
    }

    private static void addMetricFields(List<VitalDtos.DayField> fields, HealthVitalRecord row) {
        if (row == null) {
            return;
        }
        switch (row.getMetricType()) {
            case VitalMetricTypes.BP -> {
                fields.add(field("systolic", "收缩压", num(row.getSystolic()), "mmHg"));
                fields.add(field("diastolic", "舒张压", num(row.getDiastolic()), "mmHg"));
            }
            case VitalMetricTypes.HR -> fields.add(field("hrBpm", "心率", num(row.getHrBpm()), "bpm"));
            case VitalMetricTypes.SPO2 -> fields.add(field("spo2Pct", "血氧", num(row.getSpo2Pct()), "%"));
            case VitalMetricTypes.WEIGHT -> {
                fields.add(field("weightKg", "体重", num(row.getWeightKg()), "kg"));
                if (row.getBmi() != null) {
                    fields.add(field("bmi", "BMI", num(row.getBmi()), ""));
                }
                if (row.getBodyFatPct() != null) {
                    fields.add(field("bodyFatPct", "体脂率", num(row.getBodyFatPct()), "%"));
                }
            }
            case VitalMetricTypes.SLEEP -> {
                fields.add(field("sleepTotalMin", "睡眠总时长", minutesToHours(row.getSleepTotalMin()), "h"));
                if (row.getSleepDeepMin() != null) {
                    fields.add(field("sleepDeepMin", "深睡", minutesToHours(row.getSleepDeepMin()), "h"));
                }
                if (row.getSleepRemMin() != null) {
                    fields.add(field("sleepRemMin", "REM", minutesToHours(row.getSleepRemMin()), "h"));
                }
            }
            default -> {
            }
        }
    }

    private static VitalDtos.DayField field(String key, String label, String value, String unit) {
        return VitalDtos.DayField.builder().key(key).label(label).value(value).unit(unit).build();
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
        BigDecimal hours = BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 1, java.math.RoundingMode.HALF_UP);
        return hours.stripTrailingZeros().toPlainString();
    }

    private static void requireDate(LocalDate date) {
        if (date == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "date 不能为空");
        }
    }

    private static String normalizeCategoryFilter(String deviceCategory) {
        if (!StringUtils.hasText(deviceCategory)) {
            return null;
        }
        return DeviceCategories.normalize(deviceCategory);
    }

    private static boolean isVitalCategory(String category) {
        if (!StringUtils.hasText(category)) {
            return true;
        }
        String cat = category.toUpperCase(Locale.ROOT);
        if (DeviceCategories.CGM.equals(cat) || DeviceCategories.BGM.equals(cat)
                || DeviceCategories.PUMP.equals(cat) || DeviceCategories.PEN.equals(cat)) {
            return false;
        }
        return VITAL_DEVICE_CATEGORIES.contains(cat) || DeviceCategories.ALL.contains(cat);
    }
}

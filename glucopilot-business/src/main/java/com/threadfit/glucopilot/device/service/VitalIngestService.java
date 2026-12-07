package com.threadfit.glucopilot.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.threadfit.glucopilot.device.adapter.support.VitalMetricTypes;
import com.threadfit.glucopilot.device.entity.DeviceSyncVitalSample;
import com.threadfit.glucopilot.device.entity.HealthVitalRecord;
import com.threadfit.glucopilot.device.mapper.DeviceSyncVitalSampleMapper;
import com.threadfit.glucopilot.device.mapper.HealthVitalRecordMapper;
import com.threadfit.glucopilot.device.model.UnifiedVitalSample;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class VitalIngestService {

    private final HealthVitalRecordMapper healthVitalRecordMapper;
    private final DeviceSyncVitalSampleMapper deviceSyncVitalSampleMapper;

    public record IngestStats(int sampleCount, int createdCount) {
    }

    @Transactional
    public IngestStats ingest(
            Long userId,
            Long deviceId,
            String provider,
            List<UnifiedVitalSample> samples,
            Long syncLogId) {
        if (samples == null || samples.isEmpty()) {
            return new IngestStats(0, 0);
        }
        int created = 0;
        Set<String> touched = new HashSet<>();
        for (UnifiedVitalSample sample : samples) {
            if (sample == null || !sample.hasCompletePrimaryFields()) {
                continue;
            }
            String metric = VitalMetricTypes.normalize(sample.metricType());
            LocalDateTime at = sample.recordedAt() != null ? sample.recordedAt() : LocalDateTime.now();
            LocalDate date = sample.recordDate() != null ? sample.recordDate() : at.toLocalDate();

            HealthVitalRecord existing = findExisting(userId, metric, sample.externalId(), deviceId, at);
            boolean isNew;
            HealthVitalRecord row;
            if (existing == null) {
                row = new HealthVitalRecord();
                row.setUserId(userId);
                row.setIsPrimary(0);
                isNew = true;
            } else {
                row = existing;
                isNew = false;
            }
            row.setDeviceId(deviceId);
            row.setProvider(provider);
            row.setMetricType(metric);
            row.setRecordDate(date);
            row.setRecordedAt(at);
            row.setExternalId(StringUtils.hasText(sample.externalId()) ? sample.externalId() : row.getExternalId());
            copyValues(row, sample);
            if (isNew) {
                healthVitalRecordMapper.insert(row);
                created++;
            } else {
                healthVitalRecordMapper.updateById(row);
            }
            touched.add(metric + "|" + date);
            if (syncLogId != null && deviceId != null) {
                persistSnapshot(syncLogId, userId, deviceId, sample, at);
            }
        }
        for (String key : touched) {
            String[] parts = key.split("\\|", 2);
            electPrimary(userId, parts[0], LocalDate.parse(parts[1]));
        }
        return new IngestStats(samples.size(), created);
    }

    private HealthVitalRecord findExisting(
            Long userId, String metric, String externalId, Long deviceId, LocalDateTime at) {
        if (StringUtils.hasText(externalId)) {
            return healthVitalRecordMapper.selectOne(new LambdaQueryWrapper<HealthVitalRecord>()
                    .eq(HealthVitalRecord::getUserId, userId)
                    .eq(HealthVitalRecord::getMetricType, metric)
                    .eq(HealthVitalRecord::getExternalId, externalId)
                    .last("LIMIT 1"));
        }
        return healthVitalRecordMapper.selectOne(new LambdaQueryWrapper<HealthVitalRecord>()
                .eq(HealthVitalRecord::getUserId, userId)
                .eq(HealthVitalRecord::getMetricType, metric)
                .eq(deviceId != null, HealthVitalRecord::getDeviceId, deviceId)
                .eq(HealthVitalRecord::getRecordedAt, at)
                .last("LIMIT 1"));
    }

    private void electPrimary(Long userId, String metric, LocalDate date) {
        List<HealthVitalRecord> rows = healthVitalRecordMapper.selectList(new LambdaQueryWrapper<HealthVitalRecord>()
                .eq(HealthVitalRecord::getUserId, userId)
                .eq(HealthVitalRecord::getMetricType, metric)
                .eq(HealthVitalRecord::getRecordDate, date)
                .orderByDesc(HealthVitalRecord::getRecordedAt)
                .orderByDesc(HealthVitalRecord::getId));
        if (rows.isEmpty()) {
            return;
        }
        healthVitalRecordMapper.update(null, new LambdaUpdateWrapper<HealthVitalRecord>()
                .eq(HealthVitalRecord::getUserId, userId)
                .eq(HealthVitalRecord::getMetricType, metric)
                .eq(HealthVitalRecord::getRecordDate, date)
                .set(HealthVitalRecord::getIsPrimary, 0));
        HealthVitalRecord winner = rows.stream()
                .filter(r -> toSample(r).hasCompletePrimaryFields())
                .findFirst()
                .orElse(rows.get(0));
        winner.setIsPrimary(1);
        healthVitalRecordMapper.updateById(winner);
    }

    private static UnifiedVitalSample toSample(HealthVitalRecord r) {
        return new UnifiedVitalSample(
                r.getMetricType(), r.getRecordDate(), r.getRecordedAt(), r.getExternalId(),
                r.getSystolic(), r.getDiastolic(), r.getHrBpm(), r.getSpo2Pct(),
                r.getWeightKg(), r.getBmi(), r.getBodyFatPct(),
                r.getSleepTotalMin(), r.getSleepDeepMin(), r.getSleepRemMin(),
                r.getSleepLightMin(), r.getSleepAwakeMin());
    }

    private static void copyValues(HealthVitalRecord row, UnifiedVitalSample sample) {
        row.setSystolic(sample.systolic());
        row.setDiastolic(sample.diastolic());
        row.setHrBpm(sample.hrBpm());
        row.setSpo2Pct(sample.spo2Pct());
        row.setWeightKg(sample.weightKg());
        row.setBmi(sample.bmi());
        row.setBodyFatPct(sample.bodyFatPct());
        row.setSleepTotalMin(sample.sleepTotalMin());
        row.setSleepDeepMin(sample.sleepDeepMin());
        row.setSleepRemMin(sample.sleepRemMin());
        row.setSleepLightMin(sample.sleepLightMin());
        row.setSleepAwakeMin(sample.sleepAwakeMin());
    }

    private void persistSnapshot(
            Long syncLogId, Long userId, Long deviceId, UnifiedVitalSample sample, LocalDateTime at) {
        DeviceSyncVitalSample snap = new DeviceSyncVitalSample();
        snap.setSyncLogId(syncLogId);
        snap.setUserId(userId);
        snap.setDeviceId(deviceId);
        snap.setMetricType(sample.metricType());
        snap.setRecordedAt(at);
        snap.setSystolic(sample.systolic());
        snap.setDiastolic(sample.diastolic());
        snap.setHrBpm(sample.hrBpm());
        snap.setSpo2Pct(sample.spo2Pct());
        snap.setWeightKg(sample.weightKg());
        snap.setBmi(sample.bmi());
        snap.setBodyFatPct(sample.bodyFatPct());
        snap.setSleepTotalMin(sample.sleepTotalMin());
        snap.setSleepDeepMin(sample.sleepDeepMin());
        snap.setSleepRemMin(sample.sleepRemMin());
        snap.setSleepLightMin(sample.sleepLightMin());
        snap.setSleepAwakeMin(sample.sleepAwakeMin());
        deviceSyncVitalSampleMapper.insert(snap);
    }
}

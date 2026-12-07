package com.threadfit.glucopilot.device.cloud;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.device.adapter.HuaweiVitalAdapter;
import com.threadfit.glucopilot.device.adapter.support.DeviceProviders;
import com.threadfit.glucopilot.device.dto.DeviceDtos;
import com.threadfit.glucopilot.device.entity.DeviceCloudCredential;
import com.threadfit.glucopilot.device.entity.UserDevice;
import com.threadfit.glucopilot.device.model.UnifiedVitalSample;
import com.threadfit.glucopilot.device.service.DeviceSyncFacade;
import com.threadfit.glucopilot.device.service.VitalIngestService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class DeviceCloudPullService {

    private static final String THROTTLE_KEY = "device:cloud:pull:";

    private final DeviceCloudCredentialService credentialService;
    private final HuaweiHealthCloudClient healthCloudClient;
    private final HuaweiVitalAdapter huaweiVitalAdapter;
    private final VitalIngestService vitalIngestService;
    private final DeviceSyncFacade deviceSyncFacade;
    private final DeviceCloudProperties cloudProperties;
    private final StringRedisTemplate redisTemplate;

    public DeviceDtos.CloudPullResponse pull(Long userId, Long deviceId) {
        credentialService.requireHuaweiCloudReady();

        List<DeviceCloudCredential> targets = new ArrayList<>();
        if (deviceId != null) {
            UserDevice device = credentialService.requireOwnedHuaweiDevice(userId, deviceId);
            if (!Integer.valueOf(1).equals(device.getDeviceStatus())) {
                throw new BizException(ErrorCode.BIZ_REJECTED, "设备已禁用");
            }
            targets.add(credentialService.requireActiveCredential(userId, deviceId));
        } else {
            targets.addAll(credentialService.listActiveHuawei(userId));
        }

        List<DeviceDtos.SyncResultItem> allItems = new ArrayList<>();
        List<DeviceDtos.CloudPullDeviceSummary> summaries = new ArrayList<>();
        int vitalSampleTotal = 0;
        int vitalCreatedTotal = 0;

        for (DeviceCloudCredential credential : targets) {
            if (credential.getDeviceId() == null) {
                continue;
            }
            UserDevice device = credentialService.requireOwnedDevice(userId, credential.getDeviceId());
            if (!Integer.valueOf(1).equals(device.getDeviceStatus())) {
                continue;
            }
            if (!DeviceProviders.HUAWEI.equals(DeviceProviders.normalize(device.getProvider()))) {
                continue;
            }
            assertNotThrottled(userId, device.getId());

            String accessToken = credentialService.resolveAccessToken(credential);
            JsonNode glucosePayload = healthCloudClient.fetchGlucoseSamplePoints(accessToken, 7);

            DeviceDtos.SyncRequest request = new DeviceDtos.SyncRequest();
            request.setProvider(DeviceProviders.HUAWEI);
            request.setDeviceSn(device.getDeviceSn());
            request.setPayload(glucosePayload);

            DeviceDtos.SyncResponse syncResponse;
            try {
                syncResponse = deviceSyncFacade.sync(userId, request);
            } catch (BizException ex) {
                // 手表等设备可能无血糖样本；仍继续拉体征
                String msg = ex.getMessage() == null ? "" : ex.getMessage();
                if (!msg.contains("无有效血糖") && !msg.contains("不能为空")) {
                    throw ex;
                }
                Long logId = deviceSyncFacade.openSyncLog(userId, device.getId(), DeviceProviders.HUAWEI, 0, 0);
                syncResponse = DeviceDtos.SyncResponse.builder()
                        .provider(DeviceProviders.HUAWEI)
                        .items(List.of())
                        .syncLogId(String.valueOf(logId))
                        .build();
            }
            List<DeviceDtos.SyncResultItem> items = syncResponse.getItems() == null
                    ? List.of()
                    : syncResponse.getItems();
            allItems.addAll(items);

            Long syncLogId = null;
            if (StringUtils.hasText(syncResponse.getSyncLogId())) {
                try {
                    syncLogId = Long.valueOf(syncResponse.getSyncLogId());
                } catch (NumberFormatException ignored) {
                    syncLogId = null;
                }
            }

            JsonNode vitalPayload = healthCloudClient.fetchVitalPayload(accessToken, 7);
            List<UnifiedVitalSample> vitals = huaweiVitalAdapter.adapt(vitalPayload);
            VitalIngestService.IngestStats vitalStats =
                    vitalIngestService.ingest(userId, device.getId(), DeviceProviders.HUAWEI, vitals, syncLogId);
            vitalSampleTotal += vitalStats.sampleCount();
            vitalCreatedTotal += vitalStats.createdCount();

            summaries.add(DeviceDtos.CloudPullDeviceSummary.builder()
                    .deviceId(String.valueOf(device.getId()))
                    .provider(DeviceProviders.HUAWEI)
                    .itemCount(items.size())
                    .vitalSampleCount(vitalStats.sampleCount())
                    .vitalCreatedCount(vitalStats.createdCount())
                    .build());
            markThrottled(userId, device.getId());
        }

        return DeviceDtos.CloudPullResponse.builder()
                .provider(DeviceProviders.HUAWEI)
                .items(allItems)
                .devices(summaries)
                .vitalSampleCount(vitalSampleTotal)
                .vitalCreatedCount(vitalCreatedTotal)
                .build();
    }

    private void assertNotThrottled(Long userId, Long deviceId) {
        int seconds = Math.max(1, cloudProperties.getPullMinIntervalSeconds());
        Boolean ok = redisTemplate.opsForValue()
                .setIfAbsent(THROTTLE_KEY + userId + ":" + deviceId, "1", Duration.ofSeconds(seconds));
        if (Boolean.FALSE.equals(ok)) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "云同步过于频繁，请稍后再试");
        }
    }

    private void markThrottled(Long userId, Long deviceId) {
        if (!StringUtils.hasText(redisTemplate.opsForValue().get(THROTTLE_KEY + userId + ":" + deviceId))) {
            int seconds = Math.max(1, cloudProperties.getPullMinIntervalSeconds());
            redisTemplate.opsForValue()
                    .set(THROTTLE_KEY + userId + ":" + deviceId, "1", Duration.ofSeconds(seconds));
        }
    }
}

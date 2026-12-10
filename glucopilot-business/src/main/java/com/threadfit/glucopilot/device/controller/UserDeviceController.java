package com.threadfit.glucopilot.device.controller;

import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.device.dto.DeviceDtos;
import com.threadfit.glucopilot.device.service.UserDeviceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户端设备管理：列表、自助绑定、解绑、同步流水。
 * 血糖同步仍走 {@code POST /api/v1/device/glucose-sync}。
 */
@RestController
@RequestMapping("/api/v1/devices")
@RequiredArgsConstructor
public class UserDeviceController {

    private final UserDeviceService userDeviceService;

    @GetMapping
    public ApiResponse<List<DeviceDtos.DeviceItem>> listMine() {
        return ApiResponse.ok(userDeviceService.listMine(RequestContext.requireUserId()));
    }

    @PostMapping("/bind")
    public ApiResponse<DeviceDtos.DeviceItem> bind(@Valid @RequestBody DeviceDtos.BindRequest request) {
        return ApiResponse.ok(userDeviceService.bind(RequestContext.requireUserId(), request));
    }

    @PostMapping("/{id:\\d+}/unbind")
    public ApiResponse<DeviceDtos.HistoryClearResponse> unbind(
            @PathVariable Long id,
            @RequestBody(required = false) DeviceDtos.UnbindRequest request) {
        boolean deleteHistory = request != null && Boolean.TRUE.equals(request.getDeleteHistory());
        return ApiResponse.ok(userDeviceService.unbind(RequestContext.requireUserId(), id, deleteHistory));
    }

    /** 清除该设备可归因历史（体征/同步样本与流水），不解绑。 */
    @PostMapping("/{id:\\d+}/history/clear")
    public ApiResponse<DeviceDtos.HistoryClearResponse> clearHistory(@PathVariable Long id) {
        return ApiResponse.ok(userDeviceService.clearHistory(RequestContext.requireUserId(), id));
    }

    /** 本人设备近 N 次同步流水（默认 10，最大 50）。 */
    @GetMapping("/{id:\\d+}/sync-logs")
    public ApiResponse<List<DeviceDtos.SyncLogItem>> syncLogs(
            @PathVariable Long id,
            @RequestParam(defaultValue = "10") int limit) {
        return ApiResponse.ok(userDeviceService.listSyncLogs(RequestContext.requireUserId(), id, limit));
    }

    /** 本人某次同步的血糖样本快照（只读曲线）。 */
    @GetMapping("/{id:\\d+}/sync-logs/{logId:\\d+}/samples")
    public ApiResponse<DeviceDtos.SyncSamplesResponse> syncSamples(
            @PathVariable Long id, @PathVariable Long logId) {
        return ApiResponse.ok(
                userDeviceService.listSyncSamples(RequestContext.requireUserId(), id, logId));
    }

    /** 本人某次同步的体征样本快照（只读）。 */
    @GetMapping("/{id:\\d+}/sync-logs/{logId:\\d+}/vital-samples")
    public ApiResponse<DeviceDtos.VitalSyncSamplesResponse> vitalSyncSamples(
            @PathVariable Long id, @PathVariable Long logId) {
        return ApiResponse.ok(
                userDeviceService.listVitalSyncSamples(RequestContext.requireUserId(), id, logId));
    }
}

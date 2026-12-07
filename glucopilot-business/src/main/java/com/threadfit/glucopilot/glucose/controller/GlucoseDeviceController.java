package com.threadfit.glucopilot.glucose.controller;

import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.glucose.device.service.GlucoseDeviceQueryService;
import com.threadfit.glucopilot.glucose.dto.GlucoseDeviceDtos;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/glucose")
@RequiredArgsConstructor
public class GlucoseDeviceController {

    private final GlucoseDeviceQueryService glucoseDeviceQueryService;

    @GetMapping("/device-day")
    public ApiResponse<GlucoseDeviceDtos.DeviceDayResponse> deviceDay(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Long deviceId) {
        return ApiResponse.ok(
                glucoseDeviceQueryService.deviceDay(RequestContext.requireUserId(), date, deviceId));
    }
}

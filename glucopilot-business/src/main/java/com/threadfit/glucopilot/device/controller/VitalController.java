package com.threadfit.glucopilot.device.controller;

import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.device.dto.VitalDtos;
import com.threadfit.glucopilot.device.service.VitalQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/vitals")
@RequiredArgsConstructor
public class VitalController {

    private final VitalQueryService vitalQueryService;

    @GetMapping("/summary")
    public ApiResponse<VitalDtos.SummaryResponse> summary(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Long deviceId) {
        return ApiResponse.ok(vitalQueryService.summary(RequestContext.requireUserId(), date, deviceId));
    }

    @GetMapping("/day")
    public ApiResponse<VitalDtos.DayResponse> day(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) String deviceCategory,
            @RequestParam(required = false) Long deviceId) {
        return ApiResponse.ok(
                vitalQueryService.day(RequestContext.requireUserId(), date, deviceCategory, deviceId));
    }
}

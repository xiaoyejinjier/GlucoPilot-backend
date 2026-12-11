package com.threadfit.glucopilot.device.controller;

import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.device.dto.VitalDtos;
import com.threadfit.glucopilot.device.service.VitalManualService;
import com.threadfit.glucopilot.device.service.VitalQueryService;
import com.threadfit.glucopilot.device.service.VitalTrendService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** 提供当前登录用户的多体征汇总、设备日数据、实际测量趋势与手填写入。 */
@RestController
@RequestMapping("/api/v1/vitals")
@RequiredArgsConstructor
public class VitalController {

    private final VitalQueryService vitalQueryService;
    private final VitalTrendService vitalTrendService;
    private final VitalManualService vitalManualService;

    /** 单日日内点，或 startDate/endDate 区间按日聚合（最多 7 天）。 */
    @GetMapping("/trends")
    public ApiResponse<VitalDtos.TrendResponse> trends(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Long deviceId) {
        return ApiResponse.ok(vitalTrendService.trends(
                RequestContext.requireUserId(), date, startDate, endDate, deviceId));
    }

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

    /** 本人手填非血糖体征；幂等键可用 body.clientRequestId 或 X-Idempotency-Key。 */
    @PostMapping
    public ApiResponse<VitalDtos.SummaryMetric> create(
            @RequestBody VitalDtos.CreateRequest request,
            @RequestHeader(value = "X-Idempotency-Key", required = false) String idempotencyKey) {
        return ApiResponse.ok(vitalManualService.create(
                RequestContext.requireUserId(), request, idempotencyKey));
    }
}

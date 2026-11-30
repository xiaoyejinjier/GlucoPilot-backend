package com.threadfit.glucopilot.profile.health.controller;

import com.threadfit.glucopilot.common.api.*;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.profile.health.dto.HealthRecordDtos.*;
import com.threadfit.glucopilot.profile.health.entity.HealthRecordRow;
import com.threadfit.glucopilot.profile.health.service.HealthRecordService;
import com.threadfit.glucopilot.profile.health.service.HospitalRecordRecognitionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/v1")
public class HealthRecordController {
    private final HealthRecordService records;
    private final HospitalRecordRecognitionService recognition;

    @GetMapping("/health-records")
    public ResponseEntity<ApiResponse<PageResult<HealthRecordRow>>> list(
            @RequestParam(defaultValue = "ALL") String source, @Valid PageQuery page) {
        return ok(records.list(RequestContext.requireUserId(), source, page));
    }

    @PostMapping("/health-records/hospital/recognitions")
    public ResponseEntity<ApiResponse<Draft>> recognize(@Valid @RequestBody Recognize form) {
        return ok(recognition.recognize(RequestContext.requireUserId(), form.mediaId()));
    }

    @PostMapping("/health-records/hospital")
    public ResponseEntity<ApiResponse<Detail>> save(@Valid @RequestBody Save form) {
        return ok(records.save(RequestContext.requireUserId(), form));
    }

    @GetMapping("/health-records/hospital/{id}")
    public ResponseEntity<ApiResponse<Detail>> detail(@PathVariable @Positive long id) {
        return ok(records.detail(RequestContext.requireUserId(), id));
    }

    @GetMapping("/health-record-media/{id}")
    public ResponseEntity<byte[]> image(@PathVariable @Positive long id) {
        var image = records.image(RequestContext.requireUserId(), id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(image.mime()))
                .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff")
                .body(image.bytes());
    }

    private <T> ResponseEntity<ApiResponse<T>> ok(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(value));
    }
}

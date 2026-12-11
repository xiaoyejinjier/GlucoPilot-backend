package com.threadfit.glucopilot.ai.business.ocr.controller;

import com.threadfit.glucopilot.ai.business.ocr.dto.OcrDtos;
import com.threadfit.glucopilot.ai.business.ocr.dto.OcrDtos.CreateRequest;
import com.threadfit.glucopilot.ai.business.ocr.dto.OcrDtos.TaskView;
import com.threadfit.glucopilot.ai.business.ocr.service.OcrTaskService;
import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.glucose.dto.GlucoseDtos;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ocr-tasks")
@RequiredArgsConstructor
public class OcrTaskController {

    private final OcrTaskService ocrTaskService;

    @PostMapping
    public ApiResponse<TaskView> create(@Valid @RequestBody CreateRequest request) {
        return ApiResponse.ok(ocrTaskService.create(request, RequestContext.requireUserId()));
    }

    @GetMapping("/{id}")
    public ApiResponse<TaskView> detail(@PathVariable Long id) {
        return ApiResponse.ok(ocrTaskService.detail(id, RequestContext.requireUserId()));
    }

    /**
     * 确认入库：把识别出的血糖值写成一条血糖记录。
     *
     * <p>存在的理由：识别只产出 {@code suggestedValue}，落库还缺「哪天、哪个节点」；
     * 若让客户端自己拼 {@code PUT /glucose-records/by-node}，{@code sourceType} 与 {@code mediaId}
     * 一旦漏传，「这条血糖来自哪张照片」就永久丢失。这里由服务端补齐来源，客户端只回答节点与日期。</p>
     */
    @PostMapping("/{id}/apply")
    public ApiResponse<GlucoseDtos.UpsertResult> apply(
            @PathVariable Long id, @Valid @RequestBody OcrDtos.ApplyRequest request) {
        return ApiResponse.ok(ocrTaskService.apply(id, request, RequestContext.requireUserId()));
    }
}

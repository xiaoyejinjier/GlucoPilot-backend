package com.threadfit.glucopilot.consultation.controller;

import com.threadfit.glucopilot.common.api.*;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.consultation.dto.ConsultationDtos.*;
import com.threadfit.glucopilot.consultation.entity.*;
import com.threadfit.glucopilot.consultation.service.ConsultationService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import lombok.RequiredArgsConstructor;

import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 管理员问诊求助管理，与医生个人接诊入口分离，不授予医生管理权限。 */
@RestController
@Validated
@RequiredArgsConstructor
@RequestMapping("/admin/v1/consultations")
@PreAuthorize("@ss.hasRole('admin') and @ss.hasPermi('doctor:case:manage')")
public class AdminConsultationRequestController {
    private final ConsultationService service;

    /** 分页查询求助，不暴露医生问诊单和账本修改能力。 */
    @GetMapping
    public ResponseEntity<ApiResponse<PageResult<ConsultationRow>>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @Size(max = 80) String keyword,
            @Valid PageQuery page) {
        return ok(service.adminCases(status, keyword, page));
    }

    /** 管理端编辑表单只使用启用分类字典。 */
    @GetMapping("/topics")
    public ResponseEntity<ApiResponse<List<ConsultationTopic>>> topics() {
        return ok(service.topics());
    }

    /** 读取原求助和已关联图片ID，避免保存时误删原图片。 */
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminCaseDetail>> detail(@PathVariable @Positive long id) {
        return ok(service.adminCase(id));
    }

    /** 更新待接诊求助，接诊后保持原记录。 */
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminCaseDetail>> edit(
            @PathVariable @Positive long id, @Valid @RequestBody EditRequest request) {
        return ok(service.adminEdit(RequestContext.requireOpsId(), id, request));
    }

    /** 按展示版本软删除各状态求助，保留关联问诊单、订单和资金流水。 */
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable @Positive long id, @Valid @RequestBody DeleteRequest request) {
        service.adminDelete(RequestContext.requireOpsId(), id, request);
        return ok(null);
    }

    /** 管理端健康正文不使用HTTP共享缓存。 */
    private <T> ResponseEntity<ApiResponse<T>> ok(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(data));
    }
}

package com.threadfit.glucopilot.user.controller;

import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.common.api.PageQuery;
import com.threadfit.glucopilot.common.api.PageResult;
import com.threadfit.glucopilot.common.constant.PermCodes;
import com.threadfit.glucopilot.user.admin.service.AdminUserService;
import com.threadfit.glucopilot.user.dto.AdminUserDtos;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端 C 端用户查询与账号状态管理。 */
@RestController
@RequestMapping("/admin/v1/users")
@RequiredArgsConstructor
public class AdminUserController {

    private final AdminUserService adminUserService;

    /**
     * 用户列表。
     *
     * <p>{@code cancelState} 只接受 {@code recoverable} / {@code expired}，用于把「注销中还能救」与
     * 「注销中已过期」两类人分开筛；非法值 400。{@code accountStatus} 缺省时默认排除已注销(3)墓碑账号。
     */
    @GetMapping
    @PreAuthorize("@ss.hasPermi('" + PermCodes.USER_MANAGE + "')")
    public ApiResponse<PageResult<AdminUserDtos.UserItem>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer accountStatus,
            @RequestParam(required = false) String cancelState,
            @Valid PageQuery query) {
        return ApiResponse.ok(adminUserService.page(keyword, accountStatus, cancelState, query));
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.USER_MANAGE + "')")
    public ApiResponse<AdminUserDtos.UpdatedResult> updateStatus(
            @PathVariable Long id, @Valid @RequestBody AdminUserDtos.StatusRequest request) {
        return ApiResponse.ok(adminUserService.updateStatus(id, request.getAccountStatus()));
    }

    /**
     * 管理员取消注销（仅恢复，不含强制注销/清理）。
     *
     * <p>独立权限点 {@code user:cancel:recover}：能看用户不等于能改注销状态；
     * 彻底清理只能由系统 Worker 按窗口执行，管理端不提供任何绕过入口。
     */
    @PostMapping("/{id}/cancellation/recover")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.USER_CANCEL_RECOVER + "')")
    public ApiResponse<AdminUserDtos.RecoverResult> recoverCancellation(
            @PathVariable Long id, @Valid @RequestBody AdminUserDtos.RecoverRequest request) {
        return ApiResponse.ok(adminUserService.recoverCancellation(id, request.getRemark()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.USER_MANAGE + "')")
    public ApiResponse<AdminUserDtos.UserItem> detail(@PathVariable Long id) {
        return ApiResponse.ok(adminUserService.detail(id));
    }

    /** 注销记录（只读）：当前活跃凭据 + 历史凭据 + 审计事件，供详情抽屉渲染时间线。 */
    @GetMapping("/{id}/cancellation")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.USER_MANAGE + "')")
    public ApiResponse<AdminUserDtos.CancellationTrace> cancellation(@PathVariable Long id) {
        return ApiResponse.ok(adminUserService.cancellationTrace(id));
    }

    /** 健康档案详情：真实聚合用户资料/健康档案/血糖趋势/饮食汇总，供管理端档案页替换 Mock。 */
    @GetMapping("/{id}/archive")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.HEALTH_ARCHIVE_VIEW + "')")
    public ApiResponse<AdminUserDtos.Archive> archive(@PathVariable Long id) {
        return ApiResponse.ok(adminUserService.archive(id));
    }
}

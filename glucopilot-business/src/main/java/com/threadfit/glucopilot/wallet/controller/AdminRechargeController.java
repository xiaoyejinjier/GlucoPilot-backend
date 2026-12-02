package com.threadfit.glucopilot.wallet.controller;

import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.common.api.PageResult;
import com.threadfit.glucopilot.common.constant.PermCodes;
import com.threadfit.glucopilot.wallet.dto.WalletDtos;
import com.threadfit.glucopilot.wallet.service.AdminRechargeService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 用户管理中的充值记录入口；只读财务记录，沿用用户管理权限。 */
@RestController
@Validated
@RequiredArgsConstructor
@RequestMapping("/admin/v1/users")
public class AdminRechargeController {
    private final AdminRechargeService recharges;

    /** 按用户和订单状态分页读取，禁止缓存；查询不会发起支付核实或修改余额。 */
    @GetMapping("/{id}/recharge-orders")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.USER_MANAGE + "')")
    public ResponseEntity<ApiResponse<PageResult<WalletDtos.Order>>> page(
            @PathVariable @Positive long id,
            @Valid WalletDtos.OrderQuery query) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(recharges.page(id, query)));
    }
}

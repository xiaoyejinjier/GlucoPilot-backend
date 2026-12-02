package com.threadfit.glucopilot.wallet.service;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.api.PageResult;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.wallet.dto.WalletDtos;
import com.threadfit.glucopilot.wallet.mapper.WalletOrderMapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 管理端充值记录查询，复用钱包订单投影，不进入支付或资金更新流程。 */
@Service
@RequiredArgsConstructor
public class AdminRechargeService {
    private final WalletOrderMapper mapper;
    private final WalletOrderService orders;

    /**
     * 查询指定用户的充值记录，余额为每笔订单入账后的历史快照，金额单位为分。
     * 已注销账号保留的财务记录仍可查询；不存在的用户不能伪装成无充值记录。
     */
    @Transactional(readOnly = true)
    public PageResult<WalletDtos.Order> page(long userId, WalletDtos.OrderQuery query) {
        if (userId <= 0 || mapper.userExists(userId) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        return orders.list(userId, true, query);
    }
}

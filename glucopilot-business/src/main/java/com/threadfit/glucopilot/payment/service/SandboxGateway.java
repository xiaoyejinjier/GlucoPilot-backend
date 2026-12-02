package com.threadfit.glucopilot.payment.service;

import com.threadfit.glucopilot.payment.dto.SandboxPaymentDtos.Proof;
import com.threadfit.glucopilot.payment.entity.SandboxRecharge;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;

import java.util.Map;

/**
 * 支付宝沙箱适配器与底层SDK的边界；订单、钱包服务统一经PaymentService访问。
 * 当前底层实现使用IJPay。微信等新渠道通过PaymentProvider完成通知验签、状态映射和商户对账适配，
 * 不能把微信通知直接交给现有支付宝notify接口，也不能用沙箱订单承接正式资金。
 */
public interface SandboxGateway {
    String precreate(SandboxRecharge order);

    String pagePay(SandboxRecharge order);

    Proof query(SandboxRecharge order);

    default PaymentService.CloseState close(SandboxRecharge order) {
        throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "支付关单暂不可用");
    }

    boolean verify(Map<String, String> parameters);
}

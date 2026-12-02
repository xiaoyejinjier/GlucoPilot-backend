package com.threadfit.glucopilot.payment.spi;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.payment.service.PaymentService.*;

/** 渠道扩展口：下单/查单/验签及状态转换留在实现内，不泄露SDK对象到业务层。 */
public interface PaymentProvider {
    Channel channel();
    Environment environment();
    Checkout createPayment(Order order);
    Receipt queryPayment(Order order);
    default CloseState closePayment(Order order) {
        throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "当前渠道尚未接入交易关闭");
    }
    Receipt verifyNotification(Notification notification);
    default void transfer(TransferOrder order) { throw unsupported(); }
    default TransferReceipt queryTransfer(TransferOrder order) { throw unsupported(); }
    private static BizException unsupported() {
        return new BizException(ErrorCode.SERVICE_UNAVAILABLE, "当前渠道尚未接入转账能力");
    }
}

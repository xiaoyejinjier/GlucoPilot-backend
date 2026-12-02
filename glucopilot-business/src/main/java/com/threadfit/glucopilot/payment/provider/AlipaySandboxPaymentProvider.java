package com.threadfit.glucopilot.payment.provider;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.payment.config.AlipaySandboxProperties;
import com.threadfit.glucopilot.payment.dto.SandboxPaymentDtos;
import com.threadfit.glucopilot.payment.entity.SandboxRecharge;
import com.threadfit.glucopilot.payment.service.PaymentService.*;
import com.threadfit.glucopilot.payment.service.SandboxGateway;
import com.threadfit.glucopilot.payment.service.SandboxTransferGateway;
import com.threadfit.glucopilot.payment.spi.PaymentProvider;
import com.threadfit.glucopilot.wallet.withdrawal.entity.WithdrawalOrder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;

/** IJPay支付宝沙箱适配器。以后微信实现相同SPI即可，不修改PaymentService路由代码。 */
@Component
@RequiredArgsConstructor
public class AlipaySandboxPaymentProvider implements PaymentProvider {
    private final SandboxGateway gateway;
    private final SandboxTransferGateway transfers;
    private final AlipaySandboxProperties properties;

    @Override public Channel channel() { return Channel.ALIPAY; }
    @Override public Environment environment() { return Environment.SANDBOX; }

    @Override
    public Checkout createPayment(Order order) {
        var snapshot = recharge(order);
        return switch (order.mode()) {
            case PAGE -> new Checkout(order.orderNo(), Mode.PAGE, gateway.pagePay(snapshot), null, Map.of());
            case QR -> new Checkout(order.orderNo(), Mode.QR, null, gateway.precreate(snapshot), Map.of());
            case JSAPI -> throw new BizException(ErrorCode.BAD_REQUEST, "支付宝沙箱当前未接入此付款方式");
        };
    }

    @Override
    public Receipt queryPayment(Order order) {
        var proof = gateway.query(recharge(order));
        return proof == null ? null : receipt(proof);
    }

    @Override
    public CloseState closePayment(Order order) {
        return gateway.close(recharge(order));
    }

    @Override
    public Receipt verifyNotification(Notification notification) {
        // 只接受本适配器环境；先验签成功才提取金额、订单与商户。
        if (notification.environment() != environment() || !gateway.verify(notification.form()))
            throw new BizException(ErrorCode.BAD_REQUEST, "支付通知验签失败");
        var form = notification.form();
        try {
            return receipt(new SandboxPaymentDtos.Proof(form.get("out_trade_no"), form.get("trade_no"),
                    form.get("trade_status"), new BigDecimal(form.getOrDefault("total_amount", "")),
                    form.get("app_id"), form.get("seller_id")));
        } catch (NumberFormatException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "支付通知金额不正确");
        }
    }

    @Override public void transfer(TransferOrder order) { transfers.transfer(withdrawal(order)); }

    @Override
    public TransferReceipt queryTransfer(TransferOrder order) {
        var proof = transfers.query(withdrawal(order));
        if (proof == null) return null;
        State state = switch (String.valueOf(proof.status())) {
            case "SUCCESS" -> State.SUCCESS;
            case "FAIL", "CLOSED" -> State.FAILED;
            case "DEALING", "WAIT_PAY" -> State.PENDING;
            default -> State.UNKNOWN;
        };
        return new TransferReceipt(channel(), order.merchant(), proof.orderNo(), proof.providerOrderId(),
                proof.fundOrderId(), state, proof.amount(), proof.receiverUserId(), proof.errorCode());
    }

    private Receipt receipt(SandboxPaymentDtos.Proof proof) {
        var merchant = new Merchant(environment(), proof.appId(), proof.sellerId());
        checkMerchant(merchant);
        State state = switch (String.valueOf(proof.status())) {
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> State.SUCCESS;
            case "WAIT_BUYER_PAY" -> State.PENDING;
            case "TRADE_CLOSED" -> State.CLOSED;
            default -> State.UNKNOWN;
        };
        return new Receipt(channel(), merchant, proof.orderNo(), proof.tradeNo(), state, proof.amount(), proof.buyerUserId());
    }

    private SandboxRecharge recharge(Order order) {
        checkMerchant(order.merchant());
        var snapshot = new SandboxRecharge();
        snapshot.setOrderNo(order.orderNo());
        snapshot.setAmountCents(Math.toIntExact(order.amountCents()));
        snapshot.setPaymentProvider("ALIPAY_SANDBOX");
        snapshot.setPaymentMode(order.mode() == null ? null : order.mode().name());
        snapshot.setExpiresAt(order.expiresAt());
        snapshot.setSandboxAppId(order.merchant().appId());
        snapshot.setSandboxSellerId(order.merchant().merchantId());
        return snapshot;
    }

    private WithdrawalOrder withdrawal(TransferOrder order) {
        checkMerchant(order.merchant());
        var snapshot = new WithdrawalOrder();
        snapshot.setOrderNo(order.orderNo());
        snapshot.setAmountCents(Math.toIntExact(order.amountCents()));
        snapshot.setPayeeUserId(order.payeeId());
        snapshot.setSandboxAppId(order.merchant().appId());
        snapshot.setSandboxSellerId(order.merchant().merchantId());
        return snapshot;
    }

    private void checkMerchant(Merchant merchant) {
        if (!properties.ready()) throw new BizException(ErrorCode.PAYMENT_UNAVAILABLE);
        if (merchant == null || merchant.environment() != environment()
                || !Objects.equals(properties.getAppId(), merchant.appId())
                || !Objects.equals(properties.getSellerId(), merchant.merchantId()))
            throw new BizException(ErrorCode.CONFLICT, "订单商户与当前支付宝沙箱配置不一致");
    }
}

package com.threadfit.glucopilot.payment.service;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.payment.spi.PaymentProvider;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 业务唯一支付入口。业务层只需import本类，按渠道调用，不直接依赖支付宝/微信SDK。
 * 新渠道实现PaymentProvider并注册Spring Bean即可参与路由；账务仍由订单/钱包事务处理。
 */
@Service
public class PaymentService {
    public enum Channel { ALIPAY, WECHAT }
    public enum Environment { SANDBOX, PRODUCTION }
    public enum Mode { PAGE, QR, JSAPI }
    public enum State { PENDING, SUCCESS, CLOSED, FAILED, UNKNOWN }
    public enum CloseState { CLOSED, NOT_FOUND, RECHECK }

    /** 商户快照来自服务端订单，不能使用前端临时提交的收款商户或金额。 */
    public record Merchant(Environment environment, String appId, String merchantId) {}
    public record Order(String orderNo, long amountCents, Mode mode,
                        LocalDateTime expiresAt, Merchant merchant, Map<String, String> channelParameters) {
        // 为微信JSAPI的openid等保留扩展参数；应由服务端身份映射取得，不接收前端成功标记。
        public Order {
            channelParameters = channelParameters == null ? Map.of() : Map.copyOf(channelParameters);
        }
        public Order(String orderNo, long amountCents, Mode mode, LocalDateTime expiresAt, Merchant merchant) {
            this(orderNo, amountCents, mode, expiresAt, merchant, Map.of());
        }
        @Override public String toString() { return "Order[orderNo=" + orderNo + ", mode=" + mode + ", channelParameters=redacted]"; }
    }
    public record Checkout(String orderNo, Mode mode, String pageUrl, String qrCode,
                           Map<String, String> clientParameters) {
        public Checkout { clientParameters = clientParameters == null ? Map.of() : Map.copyOf(clientParameters); }
        @Override public String toString() { return "Checkout[orderNo=" + orderNo + ", mode=" + mode + ", paymentData=redacted]"; }
    }
    /** 只能由渠道适配器从已验签的服务端响应/通知产生，不能作为前端入账接口。 */
    public record Receipt(Channel channel, Merchant merchant, String orderNo, String tradeNo,
                          State state, BigDecimal amount, String payerId) {}
    public record TransferOrder(String orderNo, long amountCents, Merchant merchant, String payeeId) {}
    public record TransferReceipt(Channel channel, Merchant merchant, String orderNo,
                                  String providerOrderId, String fundOrderId, State state,
                                  BigDecimal amount, String payeeId, String errorCode) {}

    /** 微信等渠道需要原始body及签名头；支付宝使用表单。复制请求，避免验签后被改写。 */
    public record Notification(Environment environment, Map<String, String> headers,
                               Map<String, String> form, byte[] body) {
        public Notification {
            headers = headers == null ? Map.of() : Map.copyOf(headers);
            form = form == null ? Map.of() : Map.copyOf(form);
            body = body == null ? new byte[0] : body.clone();
        }
        @Override public byte[] body() { return body.clone(); }
        @Override public String toString() { return "Notification[environment=" + environment + ", payload=redacted]"; }
    }

    private record Route(Channel channel, Environment environment) {}
    private final Map<Route, PaymentProvider> providers;

    public PaymentService(List<PaymentProvider> candidates) {
        var routes = new HashMap<Route, PaymentProvider>();
        for (PaymentProvider provider : candidates) {
            var key = new Route(Objects.requireNonNull(provider.channel()), Objects.requireNonNull(provider.environment()));
            if (routes.putIfAbsent(key, provider) != null)
                throw new IllegalStateException("支付渠道重复注册：" + key);
        }
        providers = Map.copyOf(routes);
    }

    /** 创建付款入口不表示付款成功；只返回链接、二维码或小程序调起参数。 */
    public Checkout createPayment(Channel channel, Order order) {
        if (order == null) throw new BizException(ErrorCode.BAD_REQUEST, "缺少支付订单");
        validate(order.orderNo(), order.amountCents(), order.merchant());
        if (order.mode() == null || order.expiresAt() == null || !order.expiresAt().isAfter(LocalDateTime.now()))
            throw new BizException(ErrorCode.CONFLICT, "订单已过期或付款方式不正确，请重新查询订单");
        var checkout = provider(channel, order.merchant().environment()).createPayment(order);
        if (checkout == null || !Objects.equals(checkout.orderNo(), order.orderNo()) || checkout.mode() != order.mode())
            throw invalid();
        if ((order.mode() == Mode.PAGE && blank(checkout.pageUrl()))
                || (order.mode() == Mode.QR && blank(checkout.qrCode()))
                || (order.mode() == Mode.JSAPI && checkout.clientParameters().isEmpty())) throw invalid();
        return checkout;
    }

    /** 查询允许订单已过期：过期只限制新建付款入口，不能阻止确认迟到的付款结果。 */
    public Receipt queryPayment(Channel channel, Order order) {
        if (order == null) throw new BizException(ErrorCode.BAD_REQUEST, "缺少支付订单");
        validate(order.orderNo(), order.amountCents(), order.merchant());
        Receipt receipt = provider(channel, order.merchant().environment()).queryPayment(order);
        if (receipt != null) {
            verifyScope(channel, order.merchant(), receipt.channel(), receipt.merchant());
            if (!Objects.equals(order.orderNo(), receipt.orderNo()) || receipt.state() == null) throw invalid();
            if (receipt.state() == State.SUCCESS) verifyPaid(order.amountCents(), receipt.amount(), receipt.tradeNo());
        }
        return receipt;
    }

    /** 关单与查单一样按已保存商户路由；结果不明确时必须重新核实，不能提前关闭账本。 */
    public CloseState closePayment(Channel channel, Order order) {
        if (order == null) throw new BizException(ErrorCode.BAD_REQUEST, "缺少支付订单");
        validate(order.orderNo(), order.amountCents(), order.merchant());
        CloseState state = provider(channel, order.merchant().environment()).closePayment(order);
        if (state == null) throw invalid();
        return state;
    }

    /** 适配器先验签/解密再返回统一凭据；HTTP应答形式由各渠道Controller保留。 */
    public Receipt verifyNotification(Channel channel, Notification notification) {
        if (notification == null) throw new BizException(ErrorCode.BAD_REQUEST, "缺少支付通知");
        Receipt receipt = provider(channel, notification.environment()).verifyNotification(notification);
        if (receipt == null || receipt.channel() != channel || receipt.merchant() == null
                || receipt.merchant().environment() != notification.environment() || receipt.state() == null
                || blank(receipt.orderNo())) throw invalid();
        requireMerchant(receipt.merchant());
        if (receipt.state() == State.SUCCESS &&
                (receipt.amount() == null
                        || receipt.amount().signum() <= 0
                        || blank(receipt.tradeNo())
                )
        )
            throw invalid();
        return receipt;
    }

    public void transfer(Channel channel, TransferOrder order) {
        if (order == null) throw new BizException(ErrorCode.BAD_REQUEST, "缺少转账订单");
        validate(order.orderNo(), order.amountCents(), order.merchant());
        if (blank(order.payeeId())) throw new BizException(ErrorCode.BAD_REQUEST, "缺少收款账号");
        provider(channel, order.merchant().environment()).transfer(order);
    }

    public TransferReceipt queryTransfer(Channel channel, TransferOrder order) {
        if (order == null) throw new BizException(ErrorCode.BAD_REQUEST, "缺少转账订单");
        validate(order.orderNo(), order.amountCents(), order.merchant());
        if (blank(order.payeeId())) throw new BizException(ErrorCode.BAD_REQUEST, "缺少收款账号");
        TransferReceipt result = provider(channel, order.merchant().environment()).queryTransfer(order);
        if (result != null) {
            verifyScope(channel, order.merchant(), result.channel(), result.merchant());
            if (!Objects.equals(order.orderNo(), result.orderNo()) || result.state() == null
                    || (!blank(result.payeeId()) && !Objects.equals(order.payeeId(), result.payeeId()))) throw invalid();
            if (result.state() == State.SUCCESS) verifyPaid(order.amountCents(), result.amount(), result.providerOrderId());
        }
        return result;
    }

    private PaymentProvider provider(Channel channel, Environment environment) {
        if (channel == null || environment == null) throw new BizException(ErrorCode.BAD_REQUEST, "缺少支付渠道或环境");
        var provider = providers.get(new Route(channel, environment));
        if (provider == null)
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "该支付渠道或环境尚未接入");
        return provider;
    }

    private void validate(String orderNo, long amountCents, Merchant merchant) {
        if (orderNo == null || !orderNo.matches("[A-Za-z0-9_-]{1,64}") || amountCents <= 0)
            throw new BizException(ErrorCode.BAD_REQUEST, "支付单号或金额不正确");
        requireMerchant(merchant);
    }
    private void requireMerchant(Merchant merchant) {
        if (merchant == null || merchant.environment() == null || blank(merchant.appId()) || blank(merchant.merchantId()))
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少订单商户快照");
    }
    private void verifyScope(Channel requested, Merchant expected, Channel actual, Merchant merchant) {
        if (requested != actual || !Objects.equals(expected, merchant)) throw invalid();
    }
    private void verifyPaid(long expectedCents, BigDecimal amount, String tradeNo) {
        if (amount == null || amount.compareTo(BigDecimal.valueOf(expectedCents, 2)) != 0 || blank(tradeNo)) throw invalid();
    }
    private boolean blank(String value) { return value == null || value.isBlank(); }
    private BizException invalid() { return new BizException(ErrorCode.CONFLICT, "支付渠道返回结果与订单不一致，请核对后重试"); }
}

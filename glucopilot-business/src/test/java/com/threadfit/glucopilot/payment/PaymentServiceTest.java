package com.threadfit.glucopilot.payment;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.payment.service.PaymentService;
import com.threadfit.glucopilot.payment.service.PaymentService.*;
import com.threadfit.glucopilot.payment.spi.PaymentProvider;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 本地假适配器验证扩展口，不配置微信商户、不请求任何真实支付服务。 */
class PaymentServiceTest {
    @Test void closeUsesUnifiedChannelAndRejectsUnknownResults() {
        var alipay = provider(Channel.ALIPAY, Environment.SANDBOX);
        var service = new PaymentService(List.of(alipay));
        var order = order(Mode.PAGE);
        when(alipay.closePayment(order)).thenReturn(CloseState.CLOSED, CloseState.NOT_FOUND, CloseState.RECHECK, null);
        assertEquals(CloseState.CLOSED, service.closePayment(Channel.ALIPAY, order));
        assertEquals(CloseState.NOT_FOUND, service.closePayment(Channel.ALIPAY, order));
        assertEquals(CloseState.RECHECK, service.closePayment(Channel.ALIPAY, order));
        assertThrows(BizException.class, () -> service.closePayment(Channel.ALIPAY, order));
        assertThrows(BizException.class, () -> service.closePayment(Channel.WECHAT, order));
    }

    private final Merchant merchant = new Merchant(Environment.SANDBOX, "app-fixture", "merchant-fixture");
    private Order order(Mode mode) { return new Order("ORDER_fixture", 100, mode, LocalDateTime.now().plusMinutes(10), merchant); }
    private PaymentProvider provider(Channel channel, Environment environment) {
        var provider = mock(PaymentProvider.class);
        when(provider.channel()).thenReturn(channel);
        when(provider.environment()).thenReturn(environment);
        return provider;
    }
    private Receipt paid(Channel channel, Merchant merchant, String amount) {
        return new Receipt(channel, merchant, "ORDER_fixture", "TRADE_fixture", State.SUCCESS, new BigDecimal(amount), "payer-fixture");
    }

    @Test void oneEntryRoutesAlipayAndAnAddedWechatAdapterWithoutBusinessChanges() {
        var alipay = provider(Channel.ALIPAY, Environment.SANDBOX);
        var wechat = provider(Channel.WECHAT, Environment.SANDBOX);
        var service = new PaymentService(List.of(alipay, wechat));
        var aliOrder = order(Mode.PAGE);
        var wxOrder = new Order("ORDER_fixture", 100, Mode.JSAPI, LocalDateTime.now().plusMinutes(10),
                merchant, Map.of("openid", "openid-fixture"));
        when(alipay.createPayment(aliOrder)).thenReturn(new Checkout("ORDER_fixture", Mode.PAGE, "https://sandbox.example.test/checkout", null, Map.of()));
        when(wechat.createPayment(wxOrder)).thenReturn(new Checkout("ORDER_fixture", Mode.JSAPI, null, null, Map.of("package", "prepay_id=fixture")));
        assertNotNull(service.createPayment(Channel.ALIPAY, aliOrder).pageUrl());
        assertEquals("prepay_id=fixture", service.createPayment(Channel.WECHAT, wxOrder).clientParameters().get("package"));
        assertEquals("openid-fixture", wxOrder.channelParameters().get("openid"));
        verify(alipay, never()).createPayment(wxOrder);
        verify(wechat, never()).createPayment(aliOrder);
    }

    @Test void unavailableChannelOrProductionEnvironmentNeverFallsBackToSandbox() {
        var alipay = provider(Channel.ALIPAY, Environment.SANDBOX);
        var service = new PaymentService(List.of(alipay));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE,
                assertThrows(BizException.class, () -> service.createPayment(Channel.WECHAT, order(Mode.PAGE))).getErrorCode());
        var production = new Order("ORDER_fixture", 100, Mode.PAGE, LocalDateTime.now().plusMinutes(1),
                new Merchant(Environment.PRODUCTION, "app-fixture", "merchant-fixture"));
        assertThrows(BizException.class, () -> service.createPayment(Channel.ALIPAY, production));
        verify(alipay, never()).createPayment(any());
    }

    @Test void duplicateRegistrationFailsAtStartupRatherThanChoosingAnArbitraryMerchant() {
        var one = provider(Channel.ALIPAY, Environment.SANDBOX);
        var two = provider(Channel.ALIPAY, Environment.SANDBOX);
        assertThrows(IllegalStateException.class, () -> new PaymentService(List.of(one, two)));
    }

    @Test void rejectsCrossChannelMerchantAmountAndOrderResults() {
        var provider = provider(Channel.ALIPAY, Environment.SANDBOX);
        var service = new PaymentService(List.of(provider));
        for (var receipt : List.of(paid(Channel.WECHAT, merchant, "1.00"),
                paid(Channel.ALIPAY, new Merchant(Environment.SANDBOX, "other-app", "merchant-fixture"), "1.00"),
                paid(Channel.ALIPAY, merchant, "2.00"),
                new Receipt(Channel.ALIPAY, merchant, "OTHER_ORDER", "TRADE_fixture", State.SUCCESS, new BigDecimal("1.00"), "payer"))) {
            when(provider.queryPayment(any())).thenReturn(receipt);
            assertThrows(BizException.class, () -> service.queryPayment(Channel.ALIPAY, order(Mode.PAGE)));
        }
    }

    @Test void expiredOrdersRemainQueryableButCannotGenerateNewCheckout() {
        var provider = provider(Channel.ALIPAY, Environment.SANDBOX);
        var service = new PaymentService(List.of(provider));
        var expired = new Order("ORDER_fixture", 100, Mode.PAGE, LocalDateTime.now().minusMinutes(2), merchant);
        when(provider.queryPayment(expired)).thenReturn(paid(Channel.ALIPAY, merchant, "1.00"));
        assertThrows(BizException.class, () -> service.createPayment(Channel.ALIPAY, expired));
        assertEquals(State.SUCCESS, service.queryPayment(Channel.ALIPAY, expired).state());
        verify(provider, never()).createPayment(any());
    }

    @Test void notificationOwnsImmutableFormHeadersAndOriginalBody() {
        var parameters = new HashMap<>(Map.of("openid", "openid-fixture"));
        var order = new Order("ORDER_fixture", 100, Mode.JSAPI, LocalDateTime.now().plusMinutes(1), merchant, parameters);
        parameters.put("openid", "tampered");
        assertEquals("openid-fixture", order.channelParameters().get("openid"));
        assertFalse(order.toString().contains("openid-fixture"));
        var form = new HashMap<>(Map.of("out_trade_no", "ORDER_fixture"));
        var headers = new HashMap<>(Map.of("Signature", "fixture-signature"));
        byte[] body = {1, 2, 3};
        var notification = new Notification(Environment.SANDBOX, headers, form, body);
        form.put("out_trade_no", "tampered"); headers.put("Signature", "tampered"); body[0] = 9;
        notification.body()[1] = 9;
        assertEquals("ORDER_fixture", notification.form().get("out_trade_no"));
        assertEquals("fixture-signature", notification.headers().get("Signature"));
        assertArrayEquals(new byte[]{1, 2, 3}, notification.body());
        assertThrows(UnsupportedOperationException.class, () -> notification.form().put("extra", "value"));
        assertFalse(notification.toString().contains("fixture-signature"));
    }

    @Test void unsignedOrWrongChannelNotificationCannotBecomePaymentEvidence() {
        var provider = provider(Channel.ALIPAY, Environment.SANDBOX);
        var service = new PaymentService(List.of(provider));
        var request = new Notification(Environment.SANDBOX, Map.of(), Map.of(), null);
        when(provider.verifyNotification(request)).thenThrow(new BizException(ErrorCode.BAD_REQUEST));
        assertThrows(BizException.class, () -> service.verifyNotification(Channel.ALIPAY, request));
        doReturn(paid(Channel.WECHAT, merchant, "1.00")).when(provider).verifyNotification(request);
        assertThrows(BizException.class, () -> service.verifyNotification(Channel.ALIPAY, request));
    }

    @Test void payoutRequiresMatchingPayeeAmountAndChannelAndUnknownRemainsUnknown() {
        var provider = provider(Channel.ALIPAY, Environment.SANDBOX);
        var service = new PaymentService(List.of(provider));
        var request = new TransferOrder("ORDER_fixture", 100, merchant, "payee-fixture");
        when(provider.queryTransfer(request)).thenReturn(new TransferReceipt(Channel.ALIPAY, merchant, "ORDER_fixture", "PAYOUT_fixture", null, State.SUCCESS, new BigDecimal("1.00"), "other-payee", null));
        assertThrows(BizException.class, () -> service.queryTransfer(Channel.ALIPAY, request));
        when(provider.queryTransfer(request)).thenReturn(new TransferReceipt(Channel.ALIPAY, merchant, "ORDER_fixture", null, null, State.UNKNOWN, null, "payee-fixture", "PENDING_CHECK"));
        assertEquals(State.UNKNOWN, service.queryTransfer(Channel.ALIPAY, request).state());
        service.transfer(Channel.ALIPAY, request); verify(provider).transfer(request);
        assertThrows(BizException.class, () -> service.transfer(Channel.WECHAT, request));
    }

    @Test void blankPaymentPayloadCannotBeReturnedAsAUsableCheckout() {
        var provider = provider(Channel.ALIPAY, Environment.SANDBOX);
        var service = new PaymentService(List.of(provider));
        when(provider.createPayment(any())).thenReturn(new Checkout("ORDER_fixture", Mode.PAGE, "", null, Map.of()));
        assertThrows(BizException.class, () -> service.createPayment(Channel.ALIPAY, order(Mode.PAGE)));
    }
}

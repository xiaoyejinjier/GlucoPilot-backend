package com.threadfit.glucopilot.payment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.payment.controller.AlipaySandboxController;
import com.threadfit.glucopilot.payment.mapper.SandboxPaymentMapper;
import com.threadfit.glucopilot.payment.service.PaymentService;
import com.threadfit.glucopilot.payment.service.SandboxPaymentService;
import com.threadfit.glucopilot.payment.service.SandboxRechargeService;
import com.threadfit.glucopilot.wallet.service.WalletOrderService;
import java.math.BigDecimal;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.util.LinkedMultiValueMap;

/** 回调日志用于辨别验签、入账和应答结果，同时防止敏感报文与换行进入日志。 */
class SandboxCallbackDiagnosticsTest {
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger serviceLog = (Logger) LoggerFactory.getLogger(SandboxPaymentService.class);
    private final Logger controllerLog = (Logger) LoggerFactory.getLogger(AlipaySandboxController.class);
    private final SandboxRechargeService orders = mock(SandboxRechargeService.class);
    private final PaymentService gateway = mock(PaymentService.class);
    private final SandboxPaymentService payments = new SandboxPaymentService(
            orders, mock(SandboxPaymentMapper.class), gateway);
    private final AlipaySandboxController controller = new AlipaySandboxController(
            orders, payments, mock(WalletOrderService.class));

    @BeforeEach
    void setup() {
        RequestContext.clear();
        RequestContext.setRequestId("callback-test-request");
        appender.start();
        serviceLog.addAppender(appender);
        controllerLog.addAppender(appender);
    }

    @AfterEach
    void cleanup() {
        serviceLog.detachAppender(appender);
        controllerLog.detachAppender(appender);
        appender.stop();
        RequestContext.clear();
    }

    @Test
    void acceptedNotificationLogsVerifiedOrderAndExactSuccessAcknowledgement() {
        var receipt = receipt();
        when(gateway.verifyNotification(eq(PaymentService.Channel.ALIPAY), any())).thenReturn(receipt);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("out_trade_no", "SR_callback_fixture");
        form.add("sign", "sensitive_signature_fixture");
        form.add("buyer_id", "sensitive_buyer_fixture");
        assertEquals("success", controller.notify(form).getBody());
        // 重复通知仍可成功应答；日志只表示处理确认，不声称发生两次入账。
        assertEquals("success", controller.notify(form).getBody());
        verify(orders, times(2)).settle(receipt);
        assertTrue(logged().contains("stage=NOTIFY orderNo=SR_callback_fixture result=SUCCESS notificationVerified=true tradeStatus=SUCCESS"));
        assertTrue(logged().contains("stage=NOTIFY_ACK response=success requestId=callback-test-request"));
        assertFalse(logged().contains("sensitive_"));
    }

    @Test
    void failedNotificationValidationDoesNotSettleOrExposeUntrustedInput() {
        when(gateway.verifyNotification(any(), any()))
                .thenThrow(new IllegalArgumentException("sensitive_signature_error"));
        assertFalse(payments.notify(Map.of(
                "out_trade_no", "SR_fake\nsensitive_forged_log",
                "sign", "sensitive_signature_fixture")));
        verifyNoInteractions(orders);
        assertTrue(logged().contains("orderNo=N/A result=FAILURE phase=VERIFY notificationVerified=false"));
        assertFalse(logged().contains("sensitive_"));
    }

    @Test
    void settlementFailureIsDistinctFromNotificationValidationFailure() {
        when(gateway.verifyNotification(any(), any())).thenReturn(receipt());
        doThrow(new IllegalStateException("sensitive_database_error"))
                .when(orders).settle(any(PaymentService.Receipt.class));
        assertFalse(payments.notify(Map.of("out_trade_no", "SR_callback_fixture")));
        assertTrue(logged().contains("result=FAILURE phase=SETTLE notificationVerified=true errorType=IllegalStateException"));
        assertFalse(logged().contains("sensitive_database_error"));
    }

    @Test
    void duplicateParametersReturnFailureWithSafeAcknowledgementLog() {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("out_trade_no", "first");
        form.add("out_trade_no", "second");
        RequestContext.setRequestId("invalid\nsensitive_request");
        var result = controller.notify(form);
        assertEquals(200, result.getStatusCode().value());
        assertEquals("failure", result.getBody());
        verifyNoInteractions(gateway, orders);
        assertTrue(logged().contains("stage=NOTIFY_ACK response=failure requestId=N/A"));
        assertFalse(logged().contains("sensitive_"));
    }

    private PaymentService.Receipt receipt() {
        return new PaymentService.Receipt(
                PaymentService.Channel.ALIPAY,
                new PaymentService.Merchant(PaymentService.Environment.SANDBOX, "app-fixture", "merchant-fixture"),
                "SR_callback_fixture", "trade-fixture", PaymentService.State.SUCCESS,
                new BigDecimal("1.00"), "sensitive_buyer_fixture");
    }

    private String logged() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.joining("\n"));
    }
}

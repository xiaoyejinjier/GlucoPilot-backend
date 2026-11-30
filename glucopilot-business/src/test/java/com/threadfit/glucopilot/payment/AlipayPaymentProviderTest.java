package com.threadfit.glucopilot.payment;

import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.payment.config.AlipaySandboxProperties;
import com.threadfit.glucopilot.payment.dto.SandboxPaymentDtos;
import com.threadfit.glucopilot.payment.provider.AlipaySandboxPaymentProvider;
import com.threadfit.glucopilot.payment.service.*;
import com.threadfit.glucopilot.payment.service.PaymentService.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AlipayPaymentProviderTest {
    private AlipaySandboxProperties properties() {
        var properties = new AlipaySandboxProperties();
        properties.setEnabled(true); properties.setAppId("2026000000000001"); properties.setSellerId("2088000000000001");
        properties.setPrivateKey("fixture-never-used-for-network"); properties.setPublicKey("fixture-never-used-for-network");
        return properties;
    }

    @Test void mapsStatusesAndPreservesOrderMerchantAmountAndPayer() {
        var gateway = mock(SandboxGateway.class);
        var properties = properties();
        var adapter = new AlipaySandboxPaymentProvider(gateway, mock(SandboxTransferGateway.class), properties);
        var order = new Order("SR_fixture", 100, Mode.PAGE, LocalDateTime.now().plusMinutes(5),
                new Merchant(Environment.SANDBOX, properties.getAppId(), properties.getSellerId()));
        for (var entry : Map.of("TRADE_SUCCESS", State.SUCCESS, "TRADE_FINISHED", State.SUCCESS,
                "WAIT_BUYER_PAY", State.PENDING, "TRADE_CLOSED", State.CLOSED, "UNRECOGNIZED", State.UNKNOWN).entrySet()) {
            when(gateway.query(any())).thenReturn(new SandboxPaymentDtos.Proof("SR_fixture", "TRADE_fixture", entry.getKey(), new BigDecimal("1.00"), properties.getAppId(), properties.getSellerId(), "buyer-fixture"));
            var receipt = adapter.queryPayment(order);
            assertEquals(entry.getValue(), receipt.state()); assertEquals("buyer-fixture", receipt.payerId());
            assertEquals(order.merchant(), receipt.merchant()); assertEquals("1.00", receipt.amount().toPlainString());
        }
        when(gateway.pagePay(any())).thenReturn("https://sandbox.example.test/payment");
        assertNotNull(adapter.createPayment(order).pageUrl());
        verify(gateway).pagePay(argThat(snapshot -> snapshot.getAmountCents() == 100 && snapshot.getOrderNo().equals("SR_fixture") && snapshot.getSandboxSellerId().equals(properties.getSellerId())));
    }

    @Test void merchantMismatchAndUnsupportedModeCannotReachSdk() {
        var gateway = mock(SandboxGateway.class);
        var properties = properties();
        var adapter = new AlipaySandboxPaymentProvider(gateway, mock(SandboxTransferGateway.class), properties);
        var merchant = new Merchant(Environment.PRODUCTION, properties.getAppId(), properties.getSellerId());
        assertThrows(BizException.class, () -> adapter.createPayment(new Order("SR_fixture", 100, Mode.PAGE, LocalDateTime.now().plusMinutes(5), merchant)));
        var sandbox = new Merchant(Environment.SANDBOX, properties.getAppId(), properties.getSellerId());
        assertThrows(BizException.class, () -> adapter.createPayment(new Order("SR_fixture", 100, Mode.JSAPI, LocalDateTime.now().plusMinutes(5), sandbox)));
        verifyNoInteractions(gateway);
    }

    @Test void verifiesNotificationBeforeParsingAndRejectsWrongMerchantEvenWithValidSignature() {
        var gateway = mock(SandboxGateway.class);
        var adapter = new AlipaySandboxPaymentProvider(gateway, mock(SandboxTransferGateway.class), properties());
        var malformed = new Notification(Environment.SANDBOX, Map.of(), Map.of("total_amount", "not-money"), null);
        var error = assertThrows(BizException.class, () -> adapter.verifyNotification(malformed));
        assertEquals("支付通知验签失败", error.getMessage());
        when(gateway.verify(any())).thenReturn(true);
        var foreign = new Notification(Environment.SANDBOX, Map.of(), Map.of("total_amount", "1.00", "app_id", "other", "seller_id", "other"), null);
        assertThrows(BizException.class, () -> adapter.verifyNotification(foreign));
    }
}

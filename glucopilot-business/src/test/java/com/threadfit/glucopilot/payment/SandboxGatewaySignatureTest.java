package com.threadfit.glucopilot.payment;

import static org.junit.jupiter.api.Assertions.*;

import com.threadfit.glucopilot.payment.config.AlipaySandboxProperties;
import com.threadfit.glucopilot.payment.service.AlipaySandboxGateway;
import com.threadfit.glucopilot.payment.service.PaymentService;
import com.threadfit.glucopilot.payment.service.SandboxPaymentService;
import com.threadfit.glucopilot.payment.service.SandboxRechargeService;
import com.threadfit.glucopilot.payment.service.SandboxTransferGateway;
import com.threadfit.glucopilot.payment.provider.AlipaySandboxPaymentProvider;
import com.threadfit.glucopilot.payment.mapper.SandboxPaymentMapper;
import com.threadfit.glucopilot.payment.controller.AlipaySandboxController;
import com.threadfit.glucopilot.wallet.service.WalletOrderService;
import org.springframework.util.LinkedMultiValueMap;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.stream.Collectors;

class SandboxGatewaySignatureTest {
    @Test
    void verifiesRsa2AndRejectsTamperingOrDisabledConfiguration() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var config = new AlipaySandboxProperties();
        config.setEnabled(true);
        config.setAppId("2026000000000001");
        config.setSellerId("2088000000000001");
        config.setPrivateKey(Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()));
        config.setPublicKey(Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
        var params = new TreeMap<String, String>();
        params.put("app_id", config.getAppId());
        params.put("seller_id", config.getSellerId());
        params.put("out_trade_no", "SR_test_001");
        params.put("trade_no", "test_trade");
        params.put("total_amount", "10.00");
        params.put("trade_status", "TRADE_SUCCESS");
        String content =
                params.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(Collectors.joining("&"));
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(content.getBytes(StandardCharsets.UTF_8));
        params.put("sign_type", "RSA2");
        params.put("sign", Base64.getEncoder().encodeToString(signer.sign()));
        var gateway = new AlipaySandboxGateway(config);
        var original = Map.copyOf(params);
        var notification = new PaymentService.Notification(
                PaymentService.Environment.SANDBOX, Map.of(), params, null);
        // 生产回调使用只读快照，SDK验签不能破坏快照，也不能删除调用者的签名字段。
        assertTrue(gateway.verify(notification.form()));
        assertTrue(gateway.verify(notification.form()));
        assertEquals(original, notification.form());
        assertTrue(gateway.verify(params));
        assertEquals(original, params);

        // 使用真实SDK贯穿Controller -> 统一支付 -> 渠道适配器，覆盖仅mock网关遗漏的参数边界。
        var orders = mock(SandboxRechargeService.class);
        var provider = new AlipaySandboxPaymentProvider(gateway, mock(SandboxTransferGateway.class), config);
        var payments = new SandboxPaymentService(orders, mock(SandboxPaymentMapper.class),
                new PaymentService(List.of(provider)));
        var controller = new AlipaySandboxController(orders, payments, mock(WalletOrderService.class));
        var form = new LinkedMultiValueMap<String, String>();
        original.forEach(form::add);
        assertEquals("success", controller.notify(form).getBody());
        assertEquals("success", controller.notify(form).getBody());
        verify(orders, times(2)).settle(argThat((PaymentService.Receipt receipt) ->
                receipt.orderNo().equals("SR_test_001")
                        && receipt.state() == PaymentService.State.SUCCESS
                        && receipt.amount().toPlainString().equals("10.00")));
        assertEquals(original, notification.form());

        params.put("total_amount", "100.00");
        assertFalse(gateway.verify(params));
        clearInvocations(orders);
        form.set("total_amount", "100.00");
        assertEquals("failure", controller.notify(form).getBody());
        verifyNoInteractions(orders);
        params.put("total_amount", "10.00");
        config.setEnabled(false);
        assertFalse(gateway.verify(params));
        assertEquals(
                "https://openapi-sandbox.dl.alipaydev.com/gateway.do",
                AlipaySandboxProperties.GATEWAY);
    }
}

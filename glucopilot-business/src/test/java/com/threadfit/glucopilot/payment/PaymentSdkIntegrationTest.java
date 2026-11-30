package com.threadfit.glucopilot.payment;

import com.alipay.api.AlipayClient;
import com.alipay.api.AlipayConfig;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.ijpay.alipay.AliPayApi;
import com.sun.net.httpserver.HttpServer;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.payment.config.AlipaySandboxProperties;
import com.threadfit.glucopilot.payment.service.AlipaySandboxGateway;
import com.threadfit.glucopilot.payment.service.PaymentService;
import com.threadfit.glucopilot.payment.service.SandboxTransferGateway;
import com.threadfit.glucopilot.payment.provider.AlipaySandboxPaymentProvider;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 不调用真实支付服务：验证依赖加载、响应验签及显式客户端的并发商户隔离。 */
class PaymentSdkIntegrationTest {
    @Test
    void channelApisComeFromOneAggregateJarWithoutDuplicateModules() throws Exception {
        // 确认运行时实际加载All聚合包，而不只是pom里写了All或与独立模块重复打包。
        for (var api : new Class<?>[]{AliPayApi.class, Class.forName("com.ijpay.wxpay.WxPayApi")}) {
            String jar = api.getProtectionDomain().getCodeSource().getLocation().getPath();
            assertTrue(jar.endsWith("/IJPay-All-3.0.0.jar"), jar);
            String resource = api.getName().replace('.', '/') + ".class";
            var copies = Collections.list(api.getClassLoader().getResources(resource));
            assertEquals(1, copies.size(), resource + "应仅有一个定义");
        }
    }

    @Test
    void actualSdkParsesSignedResponseAndRejectsTamperingThroughIjpay() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var applicationKey = generator.generateKeyPair();
        var alipayKey = generator.generateKeyPair();
        var payload = """
                {"code":"10000","msg":"Success","out_trade_no":"SR_fixture",\
                "trade_no":"fixture_trade","trade_status":"TRADE_SUCCESS",\
                "total_amount":"1.00","buyer_user_id":"2088000000000002"}
                """.trim();
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(alipayKey.getPrivate());
        signer.update(payload.getBytes(StandardCharsets.UTF_8));
        String signature = Base64.getEncoder().encodeToString(signer.sign());
        var tampered = new AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gateway.do", exchange -> {
            exchange.getRequestBody().readAllBytes();
            String body = tampered.get() ? payload.replace("1.00", "9.00") : payload;
            byte[] response = ("{\"alipay_trade_query_response\":" + body
                    + ",\"sign\":\"" + signature + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(200, response.length);
            try (var output = exchange.getResponseBody()) {
                output.write(response);
            }
            exchange.close();
        });
        server.start();
        try {
            var properties = new AlipaySandboxProperties();
            properties.setEnabled(true);
            properties.setAppId("2026000000000001");
            properties.setSellerId("2088000000000001");
            properties.setPrivateKey(Base64.getEncoder().encodeToString(applicationKey.getPrivate().getEncoded()));
            properties.setPublicKey(Base64.getEncoder().encodeToString(alipayKey.getPublic().getEncoded()));
            var sdk = new AlipayConfig();
            sdk.setServerUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/gateway.do");
            sdk.setAppId(properties.getAppId());
            sdk.setPrivateKey(Base64.getEncoder().encodeToString(applicationKey.getPrivate().getEncoded()));
            sdk.setAlipayPublicKey(Base64.getEncoder().encodeToString(alipayKey.getPublic().getEncoded()));
            sdk.setSignType("RSA2");
            sdk.setCharset("UTF-8");
            sdk.setFormat("json");
            sdk.setConnectTimeout(1000);
            sdk.setReadTimeout(2000);
            var client = new DefaultAlipayClient(sdk);
            // 仅此测试重定向到本机签名夹具；生产适配器仍固定沙箱网关。
            var gateway = new AlipaySandboxGateway(properties) {
                @Override
                protected AlipayClient client() {
                    return client;
                }
            };
            var adapter = new AlipaySandboxPaymentProvider(gateway, mock(SandboxTransferGateway.class), properties);
            var payments = new PaymentService(java.util.List.of(adapter));
            var order = new PaymentService.Order("SR_fixture", 100, PaymentService.Mode.PAGE, null,
                    new PaymentService.Merchant(PaymentService.Environment.SANDBOX, properties.getAppId(), properties.getSellerId()));
            var proof = payments.queryPayment(PaymentService.Channel.ALIPAY, order);
            assertEquals(PaymentService.State.SUCCESS, proof.state());
            assertEquals(0, new BigDecimal("1.00").compareTo(proof.amount()));
            assertEquals("2088000000000002", proof.payerId());
            tampered.set(true);
            assertThrows(BizException.class, () -> payments.queryPayment(PaymentService.Channel.ALIPAY, order));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void channelApisLoadWithoutLegacyServletAdapter() {
        // 解析方法签名会加载其参数/返回类型，可发现旧javax.servlet传递依赖缺失等问题。
        assertDoesNotThrow(AliPayApi.class::getDeclaredMethods);
        assertDoesNotThrow(() -> Class.forName("com.ijpay.wxpay.WxPayApi").getDeclaredMethods());
        assertEquals(com.alibaba.fastjson.JSON.VERSION, com.alibaba.fastjson2.JSON.VERSION);
    }

    @Test
    void concurrentCallsKeepExplicitMerchantClientsSeparate() throws Exception {
        var first = mock(AlipayClient.class);
        var second = mock(AlipayClient.class);
        var firstResponse = new AlipayTradeQueryResponse();
        firstResponse.setOutTradeNo("merchant_a_fixture");
        var secondResponse = new AlipayTradeQueryResponse();
        secondResponse.setOutTradeNo("merchant_b_fixture");
        when(first.execute(any(AlipayTradeQueryRequest.class))).thenReturn(firstResponse);
        when(second.execute(any(AlipayTradeQueryRequest.class))).thenReturn(secondResponse);

        var tasks = new ArrayList<Callable<Boolean>>();
        for (int index = 0; index < 40; index++) {
            boolean useFirst = index % 2 == 0;
            tasks.add(() -> {
                var client = useFirst ? first : second;
                var expected = useFirst ? firstResponse : secondResponse;
                return AliPayApi.execute(client, new AlipayTradeQueryRequest()) == expected;
            });
        }
        try (var executor = Executors.newFixedThreadPool(4)) {
            for (var result : executor.invokeAll(tasks)) assertTrue(result.get());
        }
        verify(first, times(20)).execute(any(AlipayTradeQueryRequest.class));
        verify(second, times(20)).execute(any(AlipayTradeQueryRequest.class));
    }
}

package com.threadfit.glucopilot.payment.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.payment.dto.SandboxPaymentDtos.*;
import com.threadfit.glucopilot.payment.mapper.SandboxPaymentMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Map;

/** 支付流程协调：生成付款信息、主动查单与处理回调，两种确认路径统一进入settle完成入账。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SandboxPaymentService {
    private final SandboxRechargeService orders;
    private final SandboxPaymentMapper mapper;
    private final PaymentService paymentService;

    // 网络调用在数据库事务之外，避免长时间占用账号/余额行锁。
    public Payment pay(long userId, String orderNo) {
        // 【1. 身份与配置】只允许操作本人订单，并核对当前应用、商家与订单快照。
        var order = orders.owned(userId, orderNo);
        orders.checkMerchant(order);
        // 已付款或已关闭的订单只返回最终状态，不重复生成付款入口。
        if (!"PENDING".equals(order.getStatus()))
            return new Payment(
                    orderNo,
                    order.getStatus(),
                    order.getAmountCents(),
                    null,
                    null,
                    order.getExpiresAt(),
                    order.getPaymentMode(),
                    null);
        // 【2. 有效期】本地链接过期后先查付款结果，再决定是否新建充值订单。
        if (order.getExpiresAt() == null || !order.getExpiresAt().isAfter(LocalDateTime.now())) {
            refresh(userId, orderNo);
            order = orders.owned(userId, orderNo);
            if (!"PENDING".equals(order.getStatus()))
                return new Payment(orderNo, order.getStatus(), order.getAmountCents(), null, null,
                        order.getExpiresAt(), order.getPaymentMode(), null);
            throw new BizException(ErrorCode.CONFLICT, "订单已过期，支付结果待核实，请稍后刷新");
        }
        if ("PAGE".equals(order.getPaymentMode())) {
            // SDK只生成签名跳转链接。网页是否打开、是否付款均不作为入账依据。
            return new Payment(
                    orderNo,
                    order.getStatus(),
                    order.getAmountCents(),
                    null,
                    null,
                    order.getExpiresAt(),
                    "PAGE",
                    paymentService.createPayment(PaymentService.Channel.ALIPAY, paymentOrder(order)).pageUrl());
        }
        // 兼容旧扫码订单：没有二维码时才预下单，保存二维码后重新读取订单。
        if (order.getQrCode() == null) {
            String qr = paymentService.createPayment(PaymentService.Channel.ALIPAY, paymentOrder(order)).qrCode();
            mapper.saveQr(orderNo, qr);
            order = orders.owned(userId, orderNo);
        }
        return new Payment(
                orderNo,
                order.getStatus(),
                order.getAmountCents(),
                order.getQrCode(),
                png(order.getQrCode()),
                order.getExpiresAt());
    }

    /** 前端轮询或点击“查询结果”均走这里，由后端向支付宝确认，前端不能指定支付成功。 */
    public void refresh(long userId, String orderNo) {
        var order = orders.owned(userId, orderNo);
        orders.checkMerchant(order);
        // 只有待支付订单才查；claimQuery在数据库中争取查询窗口，避免多次刷新同时请求支付宝。
        if (!"PENDING".equals(order.getStatus()) || mapper.claimQuery(orderNo) == 0)
            return;
        //后端向支付宝查询
        var proof = paymentService.queryPayment(
                PaymentService.Channel.ALIPAY,
                paymentOrder(order)
        );
        if (proof != null) {
            orders.settle(proof);

            if (proof.state() != PaymentService.State.PENDING)
                return;
        }
        // 先查单，再关闭真正未付的过期单；未知状态不会到此处，网络异常也不会改账本。
        if (order.getExpiresAt() == null ||
                order.getExpiresAt().isAfter(LocalDateTime.now()))
            return;
        //已经过期：继续往下执行。
        var closed = paymentService.closePayment(
                PaymentService.Channel.ALIPAY,
                paymentOrder(order)
        );
        if (closed == PaymentService.CloseState.CLOSED ||
                closed == PaymentService.CloseState.NOT_FOUND) {
            orders.closeExpiredUnpaid(userId, orderNo);
        } else {
            // 关单时可能已经付款，重新核实并沿用幂等入账流程。
            var latest = paymentService.queryPayment(
                    PaymentService.Channel.ALIPAY,
                    paymentOrder(order)
            );
            if (latest != null) orders.settle(latest);
        }
    }

    /** 打开订单列表时核对本人过期单，限制批量大小，单次故障后停止以避免连续等待超时。 */
    public ExpiryRefresh refreshExpired(long userId) {
        int checked = 0;
        for (var order : mapper.expiredPending(userId, 5)) {
            checked++;
            try {
                refresh(userId, order.getOrderNo());
            } catch (RuntimeException ex) {
                log.warn("Expired recharge remains unconfirmed orderNo={} errorType={}",
                        order.getOrderNo(), ex.getClass().getSimpleName());
                break;
            }
        }
        return new ExpiryRefresh(checked, !mapper.expiredPending(userId, 1).isEmpty());
    }

    /** 支付宝通知先验签再对账；仅记录订单、阶段和处理结果，不记录原始参数及签名。 */
    public boolean notify(Map<String, String> parameters) {
        String orderNo = safeLogIdentifier(parameters == null ? null : parameters.get("out_trade_no"));
        String requestId = safeLogIdentifier(RequestContext.getRequestId());
        String phase = "VERIFY";
        try {
            var notification = new PaymentService.Notification(
                    PaymentService.Environment.SANDBOX,
                    Map.of(),
                    parameters,
                    null
            );
            // 验证支付宝通知，得到统一支付凭据
            var receipt = paymentService.verifyNotification(
                    PaymentService.Channel.ALIPAY,
                    notification
            );

            phase = "SETTLE";
            // 核对订单并完成幂等入账
            orders.settle(receipt);
            // settle的事务已经返回，包含首次入账或重复通知的幂等确认；不宣称再次增加余额。
            log.info("Alipay sandbox stage=NOTIFY orderNo={} result=SUCCESS notificationVerified=true tradeStatus={} requestId={}",
                    safeLogIdentifier(receipt.orderNo()), receipt.state(), requestId);
            return true;
        } catch (RuntimeException ex) {
            // 验签、金额解析或入账异常均返回failure，由回调协议和后续查单继续确认。
            log.warn("Alipay sandbox stage=NOTIFY orderNo={} result=FAILURE phase={} notificationVerified={} errorType={} requestId={}",
                    orderNo, phase, "SETTLE".equals(phase), ex.getClass().getSimpleName(), requestId);
            return false;
        }
    }

    /** 通知字段在验签前不可信，日志仅接收短标识符，避免换行注入和异常长输入。 */
    private String safeLogIdentifier(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,128}") ? value : "N/A";
    }

    private PaymentService.Order paymentOrder(com.threadfit.glucopilot.payment.entity.SandboxRecharge order) {
        return new PaymentService.Order(order.getOrderNo(), order.getAmountCents(),
                "PAGE".equals(order.getPaymentMode()) ? PaymentService.Mode.PAGE : PaymentService.Mode.QR,
                order.getExpiresAt(), new PaymentService.Merchant(PaymentService.Environment.SANDBOX,
                        order.getSandboxAppId(), order.getSandboxSellerId()));
    }

    // 旧扫码入口使用ZXing把二维码内容转换为PNG的Base64；网页付款不经过此方法。
    private String png(String value) {
        if (value == null)
            return null;
        try {
            var matrix = new MultiFormatWriter()
                    .encode(
                            value,
                            BarcodeFormat.QR_CODE,
                            400,
                            400,
                            Map.of(EncodeHintType.CHARACTER_SET, "UTF-8"));
            var output = new ByteArrayOutputStream();
            MatrixToImageWriter.writeToStream(matrix, "PNG", output);
            return Base64.getEncoder().encodeToString(output.toByteArray());
        } catch (Exception ex) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "支付码生成失败，请重试");
        }
    }
}

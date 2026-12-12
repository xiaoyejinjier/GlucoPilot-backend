package com.threadfit.glucopilot.ai.business.kb.eval.dto;

/**
 * 「跑一轮评测」的请求体。
 *
 * <p>为什么补这个类：接口原来只认 query 参数 {@code ?topK=3}，用 JSON body
 * {@code {"topK":3}} 调用时参数被静默忽略、悄悄按默认 5 跑完整整一轮（36 次检索 + 36 次重排）。
 * 静默降级比报错更糟——调用方以为跑的是 3。现在 body 与 query 都接受，body 优先。</p>
 *
 * @param topK 返回条数（最终结果条数上限，服务端会夹取到 [1, 5]）；不传按 5
 * @param mode 作答模式：{@code retrieval}=只测检索（不传即此值）；{@code answer}=逐例生成答案并判定。
 *             两种模式的指标含义不同，批次里用 {@code answer_mode} 区分，不可横向比较
 */
public record KbEvalRunRequest(Integer topK, String mode) {
}

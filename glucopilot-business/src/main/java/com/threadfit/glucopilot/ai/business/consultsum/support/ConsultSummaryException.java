package com.threadfit.glucopilot.ai.business.consultsum.support;

/**
 * 问诊结果摘要生成链路里的可预期失败。
 *
 * <h2>为什么带 {@code permanent} 标志</h2>
 * 消费端（{@code ConsultSummaryJobHandler}）需要区分两类失败：
 * <ul>
 *   <li>{@code permanent=true}：永远办不成（如医生报告为空），ack 掉、落 FAILED，不再重投；</li>
 *   <li>{@code permanent=false}：暂时办不成（模型超时、限流、输出不可解析），
 *       进死信稍后重试。</li>
 * </ul>
 * 这个区分放在异常里，处理器就不用去解析失败文案判断要不要重试。
 */
public class ConsultSummaryException extends RuntimeException {

    private final boolean permanent;

    /**
     * @param message   给人看的失败原因（落 {@code failure_reason}，不暴露堆栈）
     * @param permanent 是否永久失败（true 则不再重投）
     */
    public ConsultSummaryException(String message, boolean permanent) {
        super(message);
        this.permanent = permanent;
    }

    /** 是否永久失败。 */
    public boolean isPermanent() {
        return permanent;
    }
}

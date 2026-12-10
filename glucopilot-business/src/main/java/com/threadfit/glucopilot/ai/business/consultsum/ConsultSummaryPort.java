package com.threadfit.glucopilot.ai.business.consultsum;

import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryInput;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryResult;

/**
 * 问诊结果摘要的持久化端口（SPI）。
 *
 * <p>ai 包只依赖这个接口，具体实现放在问诊模块里（读问诊单、读报告、写 {@code consultation_summary}
 * 表），由 Spring 按类型装配。这样 ai 包就不需要 import 任何问诊模块的类，保持「ai 永不依赖业务模块」
 * 的边界。</p>
 *
 * <p>接口刻意拆成五个小方法而不是一个大方法：生成链路（ai 侧）与落库时机（业务侧）的职责分得越清，
 * 越容易在医生提交报告、患者打开详情两处复用同一套「投递 + 兜底」逻辑。</p>
 */
public interface ConsultSummaryPort {

    /**
     * 组装一次生成所需的输入；问诊或报告不存在时返回 {@code null}（生成链路据此判永久失败）。
     *
     * @param consultationId 问诊 ID
     */
    ConsultSummaryInput load(long consultationId);

    /**
     * 该问诊当前是否处于「待生成」状态；用于消费端的 {@code claim}——已 READY/FAILED 的直接 ack 跳过。
     *
     * @param consultationId 问诊 ID
     */
    boolean isPending(long consultationId);

    /**
     * 该问诊是否已生成（READY）；用于「患者打开详情时兜底补投」的判断——
     * 只有既不是 PENDING 也不是 READY（即缺失或 FAILED）才需要补投。
     *
     * @param consultationId 问诊 ID
     */
    boolean isReady(long consultationId);

    /**
     * 落一条（或把已有行重置回）PENDING，并把报告哈希更新成最新值。
     * 报告哈希由实现自行从当前报告计算（报告在库里，实现有权读），调用方不用关心怎么算。
     * 在「医生提交报告后投递」与「患者打开详情时兜底补投」两处都要先调它。
     *
     * @param consultationId 问诊 ID
     */
    void requestPending(long consultationId);

    /**
     * 把摘要推进为 READY 并写入全部内容字段；行已不是 PENDING 时静默跳过（幂等）。
     *
     * @param consultationId   问诊 ID
     * @param result           解析后的摘要字段
     * @param modelCode        真实模型编码
     * @param promptVersion    提示词版本标签
     * @param dataSnapshotJson 同期健康数据快照（生成链路传入，非模型输出）
     */
    void markReady(long consultationId, ConsultSummaryResult result, String modelCode, String promptVersion,
            String dataSnapshotJson);

    /**
     * 把摘要推进为 FAILED 并写失败原因；行已不是 PENDING 时静默跳过。
     *
     * @param consultationId 问诊 ID
     * @param reason         给人看的失败原因（不暴露堆栈）
     */
    void markFailed(long consultationId, String reason);
}

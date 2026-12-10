package com.threadfit.glucopilot.consultation.mapper;

import com.threadfit.glucopilot.consultation.entity.ConsultationSummary;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 问诊结果 AI 摘要的数据访问接口；SQL 位于同名 XML（resources/com/threadfit/glucopilot/consultation/mapper/）。
 * <p>
 * 状态机只有一条主线：insertPending 落一个 PENDING 行（或把已有行重置回 PENDING），
 * markReady / markFailed 从 PENDING 推进到终态（READY / FAILED），且都带 status='PENDING'
 * 的守卫——已 READY 的行不会被迟到的失败覆盖，反过来也一样。
 */
@Mapper
public interface ConsultationSummaryMapper {

    /** 按问诊查摘要；不存在返回 null。 */
    ConsultationSummary selectByConsultationId(@Param("consultationId") long consultationId);

    /**
     * 按患者查「已生成」的摘要，时间倒序；供 AI 只读工具 {@code get_consultation_summaries} 使用。
     * 通过 JOIN {@code consultation_request} 限定归属（只回本人），并只取 status='READY'。
     */
    java.util.List<ConsultationSummary> selectRecentByPatient(
            @Param("patientId") long patientId, @Param("limit") int limit);

    /**
     * 落一条待生成摘要：不存在则插入 PENDING，已存在则重置回 PENDING（同时更新报告哈希、清空失败原因）。
     * 供生成链路在决定「（重新）生成」后调用。
     */
    int insertPending(@Param("s") ConsultationSummary summary);

    /** 把 PENDING 推进为 READY 并写入全部内容字段；返回影响行数（0 = 已不是 PENDING，被并发跳过）。 */
    int markReady(@Param("s") ConsultationSummary summary);

    /** 把 PENDING 推进为 FAILED 并写失败原因；返回影响行数。 */
    int markFailed(@Param("consultationId") long consultationId, @Param("reason") String reason);
}

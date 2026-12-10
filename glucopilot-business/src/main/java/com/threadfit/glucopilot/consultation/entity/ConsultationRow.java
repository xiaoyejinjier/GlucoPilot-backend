package com.threadfit.glucopilot.consultation.entity;

import lombok.Data;

import java.time.LocalDateTime;

/** 问诊求助持久化查询结果，供服务层完成归属、接诊状态和版本校验。 */
@Data
public class ConsultationRow {
    private Long id;
    private Long patientId;
    private String title;
    private String topic;
    private String topicName;
    private String symptoms;
    private String glucoseNote;
    private String medicationNote;
    private boolean anonymous;

    /** WAITING待接诊、IN_PROGRESS接诊中、REPORT_READY已出单、CLOSED已结束。 */
    private String status;

    private Long doctorUserId;
    private String clientRequestId;
    private LocalDateTime createdAt;
    private String patientName;

    /** 更新与接诊共同递增的版本；客户端需提交读取时的版本，避免覆盖并发修改。 */
    private long version;

    /** 软删除标记，保留原求助、医生记录及账本关联。 */
    private boolean deleted;

    /** 求助最后修改时间，使用项目约定的业务时区。 */
    private LocalDateTime updatedAt;
}

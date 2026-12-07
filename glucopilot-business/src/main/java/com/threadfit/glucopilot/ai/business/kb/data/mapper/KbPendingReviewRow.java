package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import lombok.Data;

/** 待审队列的一行：版本 + 文档标题（一次 JOIN 取回，避免列表页 N+1）。 */
@Data
    /**
     * <p>待审队列的一行：文档身份 + 待审版本 + 提交人与提交时间。</p>
     * <p>单独一个行类型而不是复用 {@code KbDocVersion}：队列需要 {@code submittedByName}
     * （跨表取昵称）与"最新版本"语义，直接复用实体就得在 Controller 里再拼一次。</p>
     */
public class KbPendingReviewRow {

    private Long docId;

    private Integer docVersion;

    private String docCode;

    private String title;

    private String riskLevel;

    private String fileType;

    private Integer chunkCount;

    private Long submittedBy;

    private String submittedByName;

    private java.time.LocalDateTime submittedAt;
}

package com.threadfit.glucopilot.ai.business.kb.index.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

import lombok.Data;

/**
 * 知识库文档版本（{@code kb_doc_version}）——管道只关心"内容从哪来、能不能上线、解析稿是哪一版"。
 *
 * <h2>为什么只映射这一部分列</h2>
 * 这张表还有审核流转用的 {@code submitted_by/reviewed_by/reject_note} 等列，它们属于管理端状态机；
 * 管道只读「内容 + 状态 + 有效期 + 解析修订号」，写只写 {@code chunk_count/token_count}。
 * 少映射列不会影响 MyBatis-Plus（未映射列不参与 INSERT/UPDATE），但能让人一眼看出管道碰了什么。
 */
@Data
@TableName("kb_doc_version")
public class KbDocVersion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long docId;

    private Integer docVersion;

    /** UPLOAD / MANUAL / URL；MANUAL 与 URL 没有原文对象。 */
    private String sourceType;

    /** MinIO 对象 key；解析时按它读原文。 */
    private String storageKey;

    /** pdf / docx / md / txt，用于给 {@code ParseSource} 造文件名。 */
    private String fileType;

    /** 原文 sha256：同文档去重 + 幂等键。 */
    private String contentHash;

    private Integer chunkCount;

    private Integer tokenCount;

    /** DRAFT / IN_REVIEW / PUBLISHED / ARCHIVED。管道只认 PUBLISHED。 */
    private String reviewState;

    private LocalDateTime effectiveFrom;

    private LocalDateTime effectiveTo;

    /** 解析/人工修订号：每次重解析或块级编辑 +1。 */
    private Integer parsedRevision;

    private LocalDateTime gmtCreate;
}

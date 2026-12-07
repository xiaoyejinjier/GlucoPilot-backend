package com.threadfit.glucopilot.ai.business.kb.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

import lombok.Data;

/**
 * 知识库文档版本（{@code kb_doc_version}）——内容 + 治理状态 + 解析稿。
 *
 * <h2>三个"版本号"不要混</h2>
 * <ul>
 *   <li>{@code doc_version}：内容版本，对外、发布单位。运营改了原文就是新版本。</li>
 *   <li>{@code parsed_revision}：解析修订号，对内。重解析或块级修订 +1，**不改变对外版本**，
 *       同时充当块级编辑的乐观锁版本（PUT 带 baseRevision，落后即 409）。</li>
 *   <li>{@code blocks_json} 里那份块序列：派生物，随时可由原文重建（代价是丢掉人工修订）。</li>
 * </ul>
 *
 * <h2>为什么不继承 {@code BaseEntity}</h2>
 * 这张表没有 {@code is_deleted}（版本只能归档，不能删——删了引用就断链），
 * 继承 {@code BaseEntity} 会让 MyBatis-Plus 给每条 SQL 自动追加 {@code is_deleted = 0}。
 */
@Data
@TableName("kb_doc_version")
    /**
     * <p>文档的某一版：原文位置、内容指纹、审阅状态、时间窗、解析结果与统计。</p>
     * <p>三个"版本号"不要混用：{@code doc_version} 对外展示与引用；{@code parsed_revision}
     * 是块级编辑的乐观锁；{@code blocks_json} 是解析+修订后的块序列（派生物，可由原文重建）。</p>
     * <p>状态机 {@code DRAFT → IN_REVIEW → PUBLISHED → ARCHIVED}，流转全部走条件 UPDATE
     * （带旧状态谓词），靠影响行数判断是否抢到。</p>
     */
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

    private Long fileSize;

    /** 原文 sha256：同文档去重 + 幂等键。 */
    private String contentHash;

    private Integer chunkCount;

    private Integer tokenCount;

    /** DRAFT / IN_REVIEW / PUBLISHED / ARCHIVED。管道只认 PUBLISHED。 */
    private String reviewState;

    private Long submittedBy;

    private LocalDateTime submittedAt;

    /** 审阅人（{@code consultation_doctor.user_id}）；业务约束要求它 ≠ {@code submittedBy}。 */
    private Long reviewedBy;

    private LocalDateTime reviewedAt;

    private String rejectNote;

    private LocalDateTime publishedAt;

    private LocalDateTime effectiveFrom;

    private LocalDateTime effectiveTo;

    /** 说明书类文档的版本标签，仅展示（决策 D8：永远给最新版 + 一句兼容提示）。 */
    private String appVersionLabel;

    /** 解析/人工修订号：每次重解析或块级编辑 +1。 */
    private Integer parsedRevision;

    private LocalDateTime parsedAt;

    private Long parsedBy;

    /** 是否被人工改过（0 机器解析 / 1 含人工修订）：发布页要显式标注。 */
    private Integer edited;

    /**
     * 最近一次解析 + 人工修订后的块序列（JSON）。
     * <p>为什么物化：块级编辑是"就地修正"，没有可回放的语义基；每次预览都重解析 30MB PDF 也不划算。
     * 它是派生物，可由原文重建（见 V115 迁移注释）。
     */
    private String blocksJson;

    private Long createdBy;

    private LocalDateTime gmtCreate;
}

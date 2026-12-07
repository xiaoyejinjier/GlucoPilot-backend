package com.threadfit.glucopilot.ai.business.kb.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

import lombok.Data;

/**
 * 知识库分块（{@code kb_chunk}）——正文的唯一存放处，也是"向量写没写进 PG"的分辨位。
 *
 * <h2>为什么不继承 {@code BaseEntity}</h2>
 * 这张表没有 {@code is_deleted}：分块是文档的派生物，生命周期由 {@code doc_id} 决定，
 * 旧版本的块置 {@code chunk_state='SUPERSEDED'} 留档（引用不破链），不设逻辑删除。
 *
 * <h2>{@code vectorState} 是管道里最重要的一个字段</h2>
 * 它记录「MySQL 有正文、PG 有没有对应向量」：{@code PENDING → READY}，失败落 {@code FAILED}。
 * 补扫与断点续跑全看它；把它当缓存（例如"PG 里没有就算 PENDING"）会丢掉"这块试过而且失败了"的信息。
 */
@Data
@TableName("kb_chunk")
    /**
     * <p>检索单元：一篇文档一个版本切出来的一块正文。</p>
     * <p>没有 {@code is_deleted}，也不继承 {@code BaseEntity}——块的生命周期由
     * {@code chunk_state}（ACTIVE/SUPERSEDED）与版本号表达，不参与逻辑删除那一套，
     * 继承 {@code BaseEntity} 会让每条 SQL 自动追加 {@code is_deleted = 0} 而报错。</p>
     * <p>{@code vector_state} 与 {@code embed_model} 是"向量是否已就绪"的唯一判据，
     * 管道据此决定要不要重新调 embedding。</p>
     */
public class KbChunk {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long docId;

    private Integer docVersion;

    /** 文内顺序（0 基）；与 docId+docVersion 组成唯一键。 */
    private Integer chunkIndex;

    /** 如「3.2 用药注意 > 3.2.1 磺脲类」；检索结果的面包屑就是它。 */
    private String headingPath;

    /** 分块正文（含前置标题路径）。 */
    private String content;

    /** 本块 sha256：增量复用的稳定键——文档改一段，只有那一段的 hash 变。 */
    private String contentHash;

    private Integer tokenEstimate;

    /** 该块是否被人工改过（溯源用）。 */
    private Integer edited;

    private Integer charCount;

    /** SECTION / SLIDE / TABLE / CODE。 */
    private String strategy;

    private Integer blockFrom;

    private Integer blockTo;

    private Integer pageFrom;

    private Integer pageTo;

    /** ACTIVE / SUPERSEDED。 */
    private String chunkState;

    /** PENDING / READY / FAILED。 */
    private String vectorState;

    /** 生成向量的模型编码；换模型 = 全量重算。 */
    private String embedModel;

    private LocalDateTime gmtCreate;

    private LocalDateTime gmtModified;
}

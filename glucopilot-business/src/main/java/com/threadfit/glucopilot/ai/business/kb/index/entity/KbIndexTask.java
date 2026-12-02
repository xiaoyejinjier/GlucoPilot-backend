package com.threadfit.glucopilot.ai.business.kb.index.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

import lombok.Data;

/**
 * 知识库索引任务（{@code kb_index_task}）。
 *
 * <h2>为什么这个类不继承 {@code BaseEntity}</h2>
 * {@code BaseEntity} 带 {@code @TableLogic is_deleted}，而这张表**没有**逻辑删除列：
 * 任务是运行记录，{@code PENDING/FAILED} 永不自动删（它们是待办），{@code SUCCESS/CANCELLED}
 * 30 天后物理删。继承会让 MyBatis-Plus 给每条 SQL 自动追加 {@code is_deleted = 0}，
 * 直接报「Unknown column」。
 *
 * <h2>为什么没有实体行为</h2>
 * 状态推进全部走 Mapper 里的**条件 UPDATE**（{@code WHERE status='PENDING'}），
 * 而不是「查出来 set 一下再 updateById」——后者是"先查再改"，两个消费者会同时看到
 * {@code PENDING} 并都以为自己能跑。
 */
@Data
@TableName("kb_index_task")
public class KbIndexTask {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long docId;

    /** 任务针对的内容版本；开工前与 {@code kb_doc_version.doc_version} 比对，不等则 CANCELLED。 */
    private Integer docVersion;

    /** 任务创建时的解析修订号；NULL 表示不参与比对（见 V113 迁移注释）。 */
    private Integer parsedRevision;

    /** INDEX / REINDEX / PURGE。 */
    private String taskType;

    /** PENDING / RUNNING / SUCCESS / FAILED / CANCELLED。 */
    private String status;

    private Integer attempt;

    private Integer maxAttempt;

    /** 可聚合的失败码（EMBED_TIMEOUT / PG_DOWN / PARSE_CORRUPT …）。 */
    private String errorCode;

    /** 给人看的原因，截断 500。 */
    private String errorMsg;

    /** 实例标识，僵尸回收靠它区分"谁还活着"。 */
    private String leaseOwner;

    private LocalDateTime leaseUntil;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    private Long createdBy;

    private LocalDateTime gmtCreate;

    private LocalDateTime gmtModified;
}

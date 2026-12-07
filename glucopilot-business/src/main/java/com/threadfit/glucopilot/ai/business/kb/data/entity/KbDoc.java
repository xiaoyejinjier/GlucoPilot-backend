package com.threadfit.glucopilot.ai.business.kb.data.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;

import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 知识库文档身份（{@code kb_doc}）——一篇文档一行，**内容不在这一行**，在 {@code kb_doc_version}。
 *
 * <h2>为什么这里可以继承 {@code BaseEntity}</h2>
 * {@code kb_doc} 是知识库里唯一一张带逻辑删除的表（文档可以整篇删除，版本不行——版本只能归档），
 * 列名与 {@code BaseEntity} 的删除三件套完全一致，所以直接用它的 {@code @TableLogic is_deleted}。
 * 反过来，{@code kb_chunk} / {@code kb_index_task} / {@code kb_doc_version} 没有 {@code is_deleted}，
 * 那三个实体刻意不继承它，否则每条 SQL 会被自动追加 {@code is_deleted = 0}。
 *
 * <h2>为什么标题也在这里</h2>
 * 标题是"检索结果怎么显示"的属性，不属于某一次发布的内容。改标题不动内容版本，
 * 但会改 {@code gmt_modified}——审计里能看出"标题被改过"。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("kb_doc")
    /**
     * <p>文档身份：编码、标题、类目、风险级别、受众。正文与版本历史的真相在
     * {@link KbDocVersion}，这里只放"不随版本变的东西"。</p>
     * <p>可以继承 {@code BaseEntity}：本表确实带 {@code is_deleted} 与删除三件套。
     * 注意唯一键是 {@code (doc_code, is_deleted)}，删除是"软删 + 释放编码"两步合一的
     * 一条 UPDATE（见 {@code KbDocMapper#releaseCodeAndDelete}）。</p>
     */
public class KbDoc extends BaseEntity {

    /** 文档编码：运营可读的稳定标识（如 DIABETES-DIET-001），删除后仍占用（唯一键含 is_deleted）。 */
    private String docCode;

    /** MEDICAL / PRODUCT。前者要医生签发，后者运营自审即可。 */
    private String category;

    private String title;

    /** L1 可自由编辑 / L2、L3 只能改结构与非医学表述（见 BlockEditValidator）。 */
    private String riskLevel;

    /**
     * 受众：{@code USER} 只给用户 / {@code DOCTOR} 只给医生 / {@code BOTH} 两边都用。
     *
     * <p>它是「这篇文档写给谁看」，不随修订变化，所以放在身份表而不是版本表：放在版本表会让
     * 同一篇文档的不同版本受众不一致，检索时表现成「同一文档时而可见时而不可见」。
     *
     * <p>检索侧强制过滤（{@code KbDocVersionMapper.selectVisible} 只放 {@code USER}/{@code BOTH}）：
     * 面向医生的指南原文一旦进用户对话，模型会把「A 级证据」原样引用给患者，那是对象错位。
     */
    private String audience;

    /** 排序权重，越小越靠前。 */
    private Integer priority;

    private String remark;
}

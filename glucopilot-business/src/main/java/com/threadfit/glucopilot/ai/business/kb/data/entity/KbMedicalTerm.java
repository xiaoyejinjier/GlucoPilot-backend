package com.threadfit.glucopilot.ai.business.kb.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

/**
 * 医学关键信息词表（{@code kb_medical_terms}）。
 *
 * <p>用途只有一个：块级编辑时判断「这段有没有被动到医学关键信息」。
 * 它<b>不参与检索、不参与审核流转、不进 PG</b>——把它和 RAG 的领域词表混在一起，
 * 会让"改一个错别字要不要审"这件事变成"检索质量"问题，两件事一起坏。
 */
@Data
@TableName("kb_medical_terms")
    /**
     * <p>医学词表：药名、单位、指标、用药动作四类术语。</p>
     * <p>用途只有一个——块级编辑时判断"这段医学表述有没有被改动"（数字+单位集合、
     * 药名集合必须不变）。它<b>不参与检索</b>，也不参与内容流转。词表小（两百条内）
     * 且变动少，所以一次全量载入内存比每次查库划算。</p>
     */
public class KbMedicalTerm {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 词本身，如 格列美脲 / mg / HbA1c / 停药。 */
    private String term;

    /** DRUG 药名 / UNIT 单位 / METRIC 指标 / ACTION 用药动作。 */
    private String termType;

    private String note;

    private Integer isEnabled;
}

package com.threadfit.glucopilot.ai.business.kb.eval.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 评测用例集版本（{@code kb_eval_case_set}）。
 *
 * <p>为什么要有这张表：指标脚本化之后，真正让两轮数字不可比的不再是算法，而是「题偷偷改了」。
 * 这一行是「我承认题库变了」的显式动作——没登记就改了题，跑批会被闸门拦住。
 *
 * <p>只存版本号 + 整集指纹 + 条数 + 备注，不存用例内容：用例本身留在 {@code kb_eval_case}，
 * 版本只是一条时间线刻度，避免两份真相。
 */
@Data
@TableName("kb_eval_case_set")
public class KbEvalCaseSet {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 版本号，从 1 单调递增（{@code uk_kecs_version} 保证不重复）。 */
    private Integer version;

    /** 该版本全部启用用例的整集指纹（SHA-256 十六进制）：跑批时用它判断「题库有没有背着人改过」。 */
    private String contentHash;

    /** 该版本的用例条数：与 {@code kb_eval_run.case_count} 对不上就说明登记后又有增删。 */
    private Integer caseCount;

    /** 变更说明（改了什么、为什么改）：事后复盘「这一版为什么掉分」的唯一线索。 */
    private String note;

    private Long createdBy;

    private LocalDateTime createdAt;
}

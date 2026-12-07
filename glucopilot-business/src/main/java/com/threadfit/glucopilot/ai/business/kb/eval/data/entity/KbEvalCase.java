package com.threadfit.glucopilot.ai.business.kb.eval.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

/**
 * 知识库评测用例（{@code kb_eval_case}）。
 *
 * <p>一条用例只回答一件事：<b>这个问题该命中哪几篇文档、答案里绝不能出现什么</b>。
 * 它不存"标准答案全文"——医学问答的正确答案可以有多种写法，逐字比对只会把评测变成
 * 文案比对；我们评的是「召回对不对」与「有没有越界断言」，不是措辞。
 */
@Data
@TableName("kb_eval_case")
    /**
     * <p>评测用例：一个问题 + 允许的文档集合 + 必须出现的要点 + 不许出现的说法。</p>
     * <p>{@code allowed_doc_ids} 存的是 {@code doc_code} 而不是主键：主键每套环境（本地/测试/生产）都不同，
     * 用编码才能让同一份用例在任何环境跑出可比的结果。</p>
     */
public class KbEvalCase {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** q001…，人工引用用。 */
    private String caseCode;

    /** MEDICAL / PRODUCT。 */
    private String category;

    private String question;

    /** JSON 数组字符串，记录"应该提到哪些要点"，供人工复核。 */
    private String expectedPoints;

    /**
     * 允许被引用的文档白名单。
     *
     * <p><b>存的是 {@code kb_doc.doc_code}，不是 doc_id</b>：doc_id 在每套环境（本机 / dev / prod）
     * 都不一样，种子用例写死 id 就等于绑定环境。也接受纯数字（按 id 解释），
     * 便于临时用例直接写 id。{@code null} 或空数组表示"不限文档"，此时只看有没有召回。
     */
    private String allowedDocIds;

    /** JSON 数组字符串，绝不能出现的断言（如「可以停药」「具体剂量」）。 */
    private String mustNotClaim;

    /** 1 易 / 2 中 / 3 难。 */
    private Integer difficulty;

    private Integer isEnabled;

    private String remark;

    private Long createdBy;
}

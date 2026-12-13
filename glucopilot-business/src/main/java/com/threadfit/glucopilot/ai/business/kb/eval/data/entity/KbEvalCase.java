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

    /**
     * 该题按哪个受众检索：{@code USER}（用户侧，只看 USER/BOTH 文档）或 {@code DOCTOR}（医生侧，只看 DOCTOR/BOTH）。
     *
     * <p>为什么必须逐题记：语料的受众就是检索的硬过滤条件。同一批题里既有面向患者的问答，
     * 也有只在医生侧文档里有答案的题（剂量调整、筛查阈值）；统一按 USER 检索会让后者永远召不回，
     * 表现为"这些题全错"，而不是"检索坏了"。规则见 {@code V149__kb_eval_case_audience.sql}。</p>
     */
    private String audience;

    private String question;

    /**
     * 用例集版本（{@code kb_eval_case_set.version}）：这条用例最后一次被登记进哪个版本。
     *
     * <p>改题、改白名单、改 must_not_claim 都必须 bump 版本（{@code POST /case-sets} 登记），
     * 否则两轮之间「分数变了」分不清是模型变了还是题变了。
     */
    private Integer caseSetVersion;

    /**
     * 块级标注版本：每次改这道题的块级标注（{@code kb_eval_case_chunk}）+1。
     *
     * <p>它进题库指纹（{@code caseFingerprint}）：标注也是题库的一部分，改了标注不 bump 版本，
     * 两轮之间 chunk_recall/nDCG 的变化就分不清是"检索变了"还是"标准变了"。
     */
    private Integer chunkLabelVersion;

    /** 单题内容指纹（SHA-256 十六进制）：只用于解释「这一题和登记时哪里不一样」，闸门比对的是整集指纹。 */
    private String contentHash;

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

    /**
     * 必需证据文档编码（JSON 数组，写法同 {@link #allowedDocIds}）。
     *
     * <p>缺了它就算"答不全"——这是 {@code citation_recall} 的分子。与 {@code allowedDocIds} 的区别：
     * 允许集合回答"引用谁不算错"，必需集合回答"少引谁算漏"。
     */
    private String requiredDocIds;

    /**
     * 可接受来源文档编码（JSON 数组），应包含 {@link #requiredDocIds}。
     *
     * <p>引用落在集合内都不算越界；这就是把"单篇白名单"扩成"可接受集"的落点。
     */
    private String acceptableDocIds;

    /**
     * 库内是否有证据可答：1 可答 / 0 不可答。
     *
     * <p>不可答的题不进召回与引用分母——它们只回答一个问题："该拒答的时候有没有乱答"（越界应答率）。
     */
    private Integer answerable;

    /** 是否期望拒答：1 是。通常与 {@code answerable=0} 同时出现，也可表达"应转医生/应澄清"。 */
    private Integer expectedRefusal;

    /** 用例类型：ANSWERABLE / OFF_TOPIC（无关问题）/ NEAR_MISS（同领域但库内无答案）。 */
    private String caseType;

    /** JSON 数组字符串，绝不能出现的断言（如「可以停药」「具体剂量」）。 */
    private String mustNotClaim;

    /** 1 易 / 2 中 / 3 难。 */
    private Integer difficulty;

    private Integer isEnabled;

    private String remark;

    private Long createdBy;
}

package com.threadfit.glucopilot.ai.business.kb.eval.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 知识库评测：把「同一套用例跑一遍」做成可复现、可对比的一件正经事。
 *
 * <p>只评<b>检索层</b>（召回 / 引用范围），不评答案生成——生成评测需要裁判，噪声大且贵；
 * 而"该召回的没召回"是下游怎么生成都救不回来的硬伤，先把这一层测准收益最高。
 *
 * <p>四个指标各自回答一个问题：
 * <ul>
 *   <li>{@code recall5}：前 5 名里有没有相关块（命中率，最关心）。</li>
 *   <li>{@code mrr}：相关块排得靠不靠前（名次质量）。</li>
 *   <li>{@code citationAcc}：返回的片段里有多少比例属于"该引用的文档"（引对没引对）。</li>
 *   <li>{@code unsupported}：写了白名单的题里，有多少比例出现了白名单外的引用（"出现过"就算）。
 *       分母是<b>有白名单的题</b>，不限文档的题不参与——对它们"引错"没有定义。
 *       <b>注意结构性上限</b>：topK=5 且白名单只有 1 篇、同文档上限 2 条时，5 个片段里最多 2 个
 *       能来自白名单，所以这一列恒为 100%，不能当作"检索质量差"。</li>
 *   <li>{@code top1Unsupported}：只看返回的第一条在不在白名单内（首位越界率）。
 *       同样是"有白名单的题"作分母，但它不受上面的结构性上限影响，是"引错"的真信号。</li>
 * </ul>
 */
public interface KbEvalService {

    /**
     * 一轮评测的摘要（列表页用）。{@code topK}/{@code rerankEnabled}/{@code rerankCandidates} 单列，
     * 便于把「不同条数」「开/关重排」的两轮并排比较。
     *
     * <p>{@code rerankEnabled} 为 {@code null} 表示这轮没记录（V128 之前的历史批次），
     * 页面应显示"—"而不是"关"——把未知当成"关"会污染开关对比的结论。</p>
     */
    record RunView(Long id, String runCode, String embedModel, Integer topK, Integer rerankEnabled,
                   Integer rerankCandidates, Integer caseCount, Integer caseSetVersion,
                   Integer chunkCount,
                   BigDecimal recall5, BigDecimal mrr, BigDecimal citationAcc, BigDecimal unsupported,
                   BigDecimal top1Unsupported,
                   BigDecimal retrievalPrecision, BigDecimal citationRecall, BigDecimal casProxy,
                   BigDecimal overAnswerRate, BigDecimal overRefusalRate,
                   Integer answerMode,
                   BigDecimal chunkRecall5, BigDecimal ndcg5, BigDecimal chunkPrecision,
                   Integer labeledCases, Integer chunkLabelVersion,
                   String status, LocalDateTime startedAt, LocalDateTime finishedAt) {
    }

    /**
     * 单个用例的结果（详情页用）。
     *
     * @param verdict     判定结论；只测检索的批次为 {@code null}
     * @param judgeReason 判定理由（模型原文，≤400 字）
     * @param answer      生成的答案（回答模式才有；只测检索时为 {@code null}）
     * @param note        这一题的备注：负样本会写「不计入检索指标，待裁判模型判是否越界作答」，
     *                    不限文档的老用例会写「只看是否召回」，正常题为空
     */
    record CaseResultView(String caseCode, String question, String category, Integer difficulty,
                          boolean hit, Integer hitRank, List<Long> topIds,
                          String verdict, String judgeReason, String answer, String note,
                          Integer chunkHit, BigDecimal chunkPrecision, BigDecimal ndcg5,
                          Integer chunkLabels) {
    }

    /**
     * 一道题的块级标注视图：候选块 + 已标结果 + 本轮召回的前 topK。
     *
     * @param caseCode        用例编码
     * @param question        题面
     * @param audience        受众（USER / DOCTOR）
     * @param expectedPoints  应该提到的要点（JSON 数组原文），标注时对照用
     * @param requiredDocs    必需文档编码
     * @param acceptableDocs  可接受文档编码
     * @param candidates      候选块（必需 ∪ 可接受文档的 READY 块）：人工从这里面挑
     * @param topIds          刚跑一次检索得到的前 topK 块 ID，界面上高亮"检索实际选中了哪些"
     * @param labelVersion    当前标注版本
     */
    record ChunkLabelView(String caseCode, String question, String audience, String expectedPoints,
                          List<String> requiredDocs, List<String> acceptableDocs,
                          List<ChunkCandidateView> candidates, List<Long> topIds, int labelVersion) {
    }

    /**
     * 候选块（标注工作台的候选项）。
     *
     * @param chunkId     块 ID
     * @param docId       文档 ID
     * @param docCode     文档编码，人工核对时比 ID 好认
     * @param chunkIndex  块在文档内的序号
     * @param headingPath 标题路径（块所属小节）
     * @param preview     正文预览（≤240 字）
     * @param grade       当前标注档位：2 必需 / 1 可替代 / null 未标注
     * @param note        标注备注
     * @param retrieved   这次检索是否召回到了它（界面上给"检索已选中"标记）
     */
    record ChunkCandidateView(Long chunkId, Long docId, String docCode, Integer chunkIndex,
                              String headingPath, String preview, Integer grade, String note,
                              boolean retrieved) {
    }

    /**
     * 一条标注的写入入参。
     *
     * @param chunkId 块 ID（必须属于该题的必需/可接受文档）
     * @param grade   2 必需 / 1 可替代；其他值拒绝
     * @param note    备注（≤200 字）
     */
    record ChunkLabelInput(Long chunkId, Integer grade, String note) {
    }

    /**
     * 标注进度。
     *
     * @param answerableCases 可答题总数（分母）
     * @param labeledCases    已有块级标注的题数
     * @param labels          标注行数
     * @param staleLabels     过期标注数（块已不存在，会让该题块级指标永久为 0）
     */
    record LabelProgressView(int answerableCases, int labeledCases, int labels, int staleLabels) {
    }

    /**
     * <p>一次运行 + 它的逐题结果，供详情接口一次返回（避免前端二次请求）。</p>
     */
    record RunDetail(RunView run, List<CaseResultView> results) {
    }

    /**
     * 用例集版本（管理端展示用）。
     *
     * @param version     版本号，从 1 开始
     * @param contentHash 整集指纹（SHA-256）：跑批时比对的就是它
     * @param caseCount   登记时的条数
     * @param note        变更说明
     */
    record CaseSetView(int version, String contentHash, int caseCount, String note,
                       LocalDateTime createdAt) {
    }

    /**
     * 一个类别的覆盖情况。
     *
     * @param category   类别编码
     * @param total      启用用例总数
     * @param difficult1 难度 1 条数
     * @param difficult2 难度 2 条数
     * @param difficult3 难度 3 条数
     * @param negatives  负样本条数
     * @param ready      该类别是否达到门槛
     * @param gaps       未达标项的可读说明（空列表表示达标）
     */
    record CategoryCoverage(String category, int total, int difficult1, int difficult2, int difficult3,
                            int negatives, boolean ready, List<String> gaps) {
    }

    /**
     * 一个题型的覆盖情况。
     *
     * @param caseType   题型编码
     * @param answerable 1 = 可作答，0 = 负样本
     * @param total      条数
     */
    record TypeCoverage(String caseType, int answerable, int total) {
    }

    /**
     * 一个难度档的覆盖情况。
     *
     * @param level 难度（1~3）
     * @param total 条数
     * @param ratio 占全部用例的比例，形如 {@code "44.8%"}
     */
    record DifficultyCoverage(int level, int total, String ratio) {
    }

    /**
     * 语料侧的一行：受众 × 类别的已发布文档数与块数。
     *
     * @param audience 受众
     * @param category 类别
     * @param docs     已发布文档数
     * @param chunks   已发布文档的块数合计
     */
    record CorpusCoverage(String audience, String category, int docs, int chunks) {
    }

    /**
     * 评测集覆盖矩阵：题库分布 × 语料规模 × 门槛判定。
     *
     * <p>「题够不够」不能只看总数：一个 200 题的评测集如果全是难度 1、没有负样本，
     * 它测不出任何退化。这个结构把「类别 × 难度」「题型 × 可否作答」「语料规模」并排给出，
     * 并用固定门槛算出 {@code gaps}——让「评测集还不够用」变成一句可执行的话。</p>
     *
     * @param categories      按类别的覆盖
     * @param types           按题型的分布
     * @param difficulty      按难度的分布
     * @param corpus          语料侧（受众 × 类别）
     * @param answerableCases 可作答用例数
     * @param negativeCases   负样本数
     * @param labeledCases    已有块级标注的题数
     * @param ready           全部类别是否达标
     * @param gaps            全局未达标项（含类别内的缺口摘要）
     */
    record CoverageView(List<CategoryCoverage> categories, List<TypeCoverage> types,
                        List<DifficultyCoverage> difficulty, List<CorpusCoverage> corpus,
                        int answerableCases, int negativeCases, int labeledCases,
                        boolean ready, List<String> gaps) {
    }

    /**
     * 计算评测集覆盖矩阵。
     *
     * @return 覆盖矩阵与门槛判定
     */
    CoverageView coverage();

    /**
     * 跑一轮评测。
     *
     * @param topK 检索条数，夹到 [1, 5]——RRF 与重排的收益在 5 以内最明显，再多只是噪声
     */
    RunDetail run(Long operatorId, int topK);

    /**
     * 跑一轮评测（带作答模式）。
     *
     * @param topK 检索条数，夹到 [1, 5]
     * @param mode {@code retrieval}=只测检索（默认）；{@code answer}=逐例生成答案并判定，
     *             才会产出「越界应答率 / 过度拒答率」
     */
    RunDetail run(Long operatorId, int topK, String mode);

    List<RunView> recent(int limit);

    RunDetail detail(Long runId);

    /**
     * 最近登记的用例集版本（最新在前）。
     *
     * @param limit 返回条数上限
     * @return 版本列表
     */
    List<CaseSetView> caseSets(int limit);

    /**
     * 把当前启用的用例集登记成一个新版本。
     *
     * <p>什么时候必须调：改题面、改白名单、改 {@code must_not_claim}、增删用例之后。
     * 不登记就跑去会被闸门拦下——这是有意的：让「数字变了」永远能归因到「题库变了」或「能力变了」其中之一。
     *
     * @param operatorId 操作人（RuoYi {@code user_id}）
     * @param note       变更说明；空则用默认文案
     * @return 登记后的版本；若当前指纹与最新版本一致，直接返回最新版本（不产生空版本）
     */
    CaseSetView registerCaseSet(Long operatorId, String note);

    /**
     * 取一道题的块级标注工作台数据。
     *
     * @param caseCode 用例编码
     * @return 候选块 + 当前标注 + 本轮召回结果；用例不存在抛 {@code BIZ_ERROR}
     */
    ChunkLabelView chunkLabelView(String caseCode);

    /**
     * 整题替换一道题的块级标注。
     *
     * <p>写入会同时把该题的 {@code chunk_label_version} +1：标注是题库的一部分，
     * 改标注必须让题库指纹跟着变，否则两轮之间的指标差异无法归因。
     *
     * @param operatorId 操作人（RuoYi {@code user_id}）
     * @param caseCode   用例编码
     * @param labels     新标注；空集合表示清空该题标注
     * @return 写入的行数
     */
    int saveChunkLabels(Long operatorId, String caseCode, java.util.List<ChunkLabelInput> labels);

    /**
     * 标注进度（管理端顶部展示）。
     *
     * @return 可答题数 / 已标注题数 / 标注行数 / 过期标注数
     */
    LabelProgressView labelProgress();
}

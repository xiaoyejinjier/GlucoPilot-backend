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
                          String verdict, String judgeReason, String answer, String note) {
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
}

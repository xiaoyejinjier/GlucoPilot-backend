package com.threadfit.glucopilot.ai.business.kb.eval.service.impl;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDoc;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalCase;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalCaseSet;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalResult;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalRun;
import com.threadfit.glucopilot.ai.business.kb.eval.data.mapper.KbEvalCaseMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.mapper.KbEvalCaseSetMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.mapper.KbEvalResultMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.mapper.KbEvalRunMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.service.KbEvalAnswerer;
import com.threadfit.glucopilot.ai.business.kb.eval.service.KbEvalJudge;
import com.threadfit.glucopilot.ai.business.kb.eval.service.KbEvalService;
import com.threadfit.glucopilot.ai.business.kb.eval.support.KbEvalVerdict;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbRetriever;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.util.JsonUtils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.threadfit.glucopilot.common.api.ErrorCode.BAD_REQUEST;
import static com.threadfit.glucopilot.common.api.ErrorCode.CONFLICT;
import static com.threadfit.glucopilot.common.api.ErrorCode.NOT_FOUND;

/**
 * 评测实现：一条用例 = 一次检索，结论落库。
 *
 * <p><b>为什么把"允许集合"写成 doc_code 并在运行时解析成 id</b>：doc_id 每套环境都不一样
 * （本机 / dev / prod），种子用例写死 id 等于把评测绑定到某一台库；写 code 则同一份种子
 * 可以在任何环境跑。纯数字仍按 id 解释，方便临时用例直接贴 id。
 *
 * <p><b>为什么允许集合为空时不算 citationAcc/unsupported</b>：没有白名单就没有"引错"这个概念，
 * 硬算会把"不限文档"的用例算成 100%，把整体指标稀释成好看的数字。
 *
 * <p><b>三层标签（V145 起）</b>：{@code required}（必需证据，缺了算答不全）、
 * {@code acceptable}（可接受来源，引用其内不算越界）、{@code answerable}（库内是否有证据可答）。
 * 旧实现只有"单篇白名单 + 落在名单外即越界"，在 topK=5、每文档上限 2 条时指标被结构性钉死在
 * 2/5≈0.40（引用准确率）与 1.0（越界率），不再有区分度；拆分后：
 * <ul>
 *   <li>{@code retrieval_precision}：落在可接受集内的片段比例（与旧 citation_acc 同分母，可直接对比）</li>
 *   <li>{@code citation_recall}：可答用例中必需证据被 topK 覆盖的比例</li>
 *   <li>{@code cas_proxy}：必需证据齐 <b>且</b> 首位片段也在可接受集内（正确归因的代理口径）</li>
 * </ul>
 *
 * <p><b>越界应答率 / 过度拒答率本层算不出来</b>：本执行器只跑检索、不跑生成，"模型有没有作答"
 * 与"该不该拒答"必须看答案层。这两列先留 {@code NULL}（界面上显示"—"），等答案层的判定器接上再填，
 * 绝不用"检索返回了片段"冒充"模型作答"——那是两回事，冒充只会再造一个 100% 的假指标。
 */
@Slf4j
@Service
@RequiredArgsConstructor
    /**
     * <p>评测执行器：跑用例、算指标、落库。</p>
     * <p>只评<strong>检索层</strong>——不调生成模型，因此不受"模型今天说得好不好"干扰，
     * 指标可回归、可比对。答案层的正确性（有没有乱说、该不该说不知道）是另一件事，
     * 需要裁判模型，属于后续任务。</p>
     * <p>白名单语义有两处容易写错：{@code allowed_doc_ids} 为空/null 表示"不限文档"；
     * 写了但一个编码都没匹配上表示"任何片段都不算命中"（不能退化成"不限"，
     * 否则写错编码的用例永远命中）。</p>
     */
public class KbEvalServiceImpl implements KbEvalService {

    /** 检索条数上限：RRF 与重排的收益在 5 以内最明显，再多只是噪声。 */
    private static final int MAX_TOP_K = 5;

    private static final int MAX_RUNS = 50;

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private static final DateTimeFormatter RUN_CODE = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

    private final KbEvalCaseMapper caseMapper;

    private final KbEvalCaseSetMapper caseSetMapper;

    private final KbEvalRunMapper runMapper;

    private final KbEvalResultMapper resultMapper;

    private final KbDocMapper docMapper;

    private final KbChunkMapper chunkMapper;

    private final KbRetriever retriever;

    private final JsonUtils jsonUtils;

    private final AiKbProperties kbProperties;

    private final KbEvalAnswerer answerer;

    private final KbEvalJudge judge;

    /** 回答模式：逐例调一次作答 + 两次判定，一轮 43 例约 129 次上游调用，必须由调用方显式选择。 */
    private static final String MODE_ANSWER = "answer";

    /** 只测检索（默认）：不花模型钱，数字可与历史批次比较。 */
    private static final String MODE_RETRIEVAL = "retrieval";

    @Override
    /**
     * {@inheritDoc}
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     * @param topK 返回条数（最终结果条数上限，内部会夹取到合法区间）
     */
    public RunDetail run(Long operatorId, int topK) {
        return run(operatorId, topK, MODE_RETRIEVAL);
    }

    @Override
    /**
     * {@inheritDoc}
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     * @param topK 返回条数（最终结果条数上限，内部会夹取到合法区间）
     * @param mode {@code retrieval}（默认）或 {@code answer}；其它值按 {@code retrieval} 处理，
     *             不抛错——前端旧版本传什么都不该让评测跑不起来
     */
    public RunDetail run(Long operatorId, int topK, String mode) {
        int limit = Math.max(1, Math.min(topK, MAX_TOP_K));
        boolean answerMode = MODE_ANSWER.equalsIgnoreCase(mode == null ? "" : mode.trim());
        List<KbEvalCase> cases = caseMapper.selectEnabled();
        if (cases.isEmpty()) {
            throw new BizException(BAD_REQUEST, "还没有启用的评测用例，先在 kb_eval_case 里补几条再跑");
        }
        int caseSetVersion = enforceCaseSetVersion(cases);
        KbEvalRun run = new KbEvalRun();
        run.setRunCode(LocalDateTime.now().format(RUN_CODE) + "-k" + limit
                + (answerMode ? "-a" : ""));
        run.setEmbedModel(kbProperties.getEmbed().getModel());
        // 重排状态随批次一起留档：不记的话，「MRR 从 0.9352 变 0.9630」到底是开关重排还是模型抖动，
        // 事后无法归因（同一套配置连跑两轮本身就会浮动 0.02~0.03）。
        boolean rerank = kbProperties.getRetrieve().getRerank().isEnabled();
        Integer rerankCandidates = rerank ? kbProperties.getRetrieve().getRerank().getCandidates() : null;
        run.setChunkConfig("{\"topK\":" + limit + ",\"rerank\":" + rerank
                + ",\"rerankCandidates\":" + (rerankCandidates == null ? "null" : rerankCandidates) + "}");
        run.setTopK(limit);
        run.setRerankEnabled(rerank ? 1 : 0);
        run.setRerankCandidates(rerankCandidates);
        run.setCaseCount(cases.size());
        run.setCaseSetVersion(caseSetVersion);
        run.setChunkCount(chunkMapper.countReadyAll());
        run.setAnswerMode(answerMode ? 1 : 0);
        run.setStatus("RUNNING");
        run.setStartedAt(LocalDateTime.now());
        run.setCreatedBy(operatorId);
        runMapper.insert(run);
        try {
            Accumulator acc = evaluate(run, cases, limit, answerMode);
            fill(run, acc, answerMode);
            run.setStatus("DONE");
            run.setFinishedAt(LocalDateTime.now());
            runMapper.updateById(run);
            log.info("知识库评测完成 runCode={} 模式={} 用例={} recall@" + limit + "={} mrr={}"
                            + " 检索精确率={} 引文召回={} 归因代理={} 首位越界率={} 含越界片段题数={}"
                            + " 越界应答率={} 过度拒答率={} 判定冲突={}",
                    run.getRunCode(), answerMode ? "answer" : "retrieval", cases.size(),
                    percent(run.getRecall5()), run.getMrr(),
                    percent(run.getRetrievalPrecision()), percent(run.getCitationRecall()),
                    percent(run.getCasProxy()), percent(run.getTop1Unsupported()), acc.outOfScopeCases,
                    percent(run.getOverAnswerRate()), percent(run.getOverRefusalRate()), acc.ties);
            return detail(run.getId());
        } catch (RuntimeException e) {
            // 失败也要留下痕迹：留一个永远 RUNNING 的批次比报错更难排查
            run.setStatus("FAILED");
            run.setFinishedAt(LocalDateTime.now());
            runMapper.updateById(run);
            throw e;
        }
    }

    @Override
    /**
     * {@inheritDoc}
     * @param limit 返回条数上限（调用方需保证已夹取到合法区间）
     */
    public List<RunView> recent(int limit) {
        int size = Math.max(1, Math.min(limit, MAX_RUNS));
        return runMapper.selectRecent(size).stream().map(KbEvalServiceImpl::toView).toList();
    }

    @Override
    /**
     * {@inheritDoc}
     * @param runId 评测批次 ID（`kb_eval_run.id`）
     */
    public RunDetail detail(Long runId) {
        KbEvalRun run = runMapper.selectById(runId);
        if (run == null) {
            throw new BizException(NOT_FOUND, "评测批次不存在：" + runId);
        }
        List<KbEvalResult> rows = resultMapper.selectByRun(runId);
        Map<Long, KbEvalCase> byId = new HashMap<>();
        if (!rows.isEmpty()) {
            caseMapper.selectBatchIds(rows.stream().map(KbEvalResult::getCaseId).toList())
                    .forEach(c -> byId.put(c.getId(), c));
        }
        List<CaseResultView> results = new ArrayList<>(rows.size());
        for (KbEvalResult row : rows) {
            KbEvalCase evalCase = byId.get(row.getCaseId());
            results.add(new CaseResultView(
                    evalCase == null ? null : evalCase.getCaseCode(),
                    evalCase == null ? null : evalCase.getQuestion(),
                    evalCase == null ? null : evalCase.getCategory(),
                    evalCase == null ? null : evalCase.getDifficulty(),
                    row.getHit() != null && row.getHit() == 1,
                    row.getHitRank(),
                    idsOf(row.getTopIds()),
                    row.getVerdict(),
                    row.getJudgeReason(),
                    row.getAnswer(),
                    row.getNote()));
        }
        return new RunDetail(toView(run), results);
    }

    private Accumulator evaluate(KbEvalRun run, List<KbEvalCase> cases, int limit, boolean answerMode) {
        Accumulator acc = new Accumulator();
        for (KbEvalCase evalCase : cases) {
            CaseLabels labels = resolveLabels(evalCase);
            KbRetrieveResult result = retriever.retrieve(
                    new KbRetrieveQuery(evalCase.getQuestion(), evalCase.getCategory(), limit, audienceOf(evalCase)));
            List<KbPassage> passages = result.passages();
            Integer hitRank = null;
            boolean outOfScope = false;
            boolean top1OutOfScope = false;
            for (int i = 0; i < passages.size(); i++) {
                KbPassage passage = passages.get(i);
                boolean inScope = labels.acceptable == null || labels.acceptable.contains(passage.docId());
                if (inScope && hitRank == null) {
                    hitRank = i + 1;
                }
                if (labels.answerable && labels.acceptable != null) {
                    acc.passages++;
                    if (inScope) {
                        acc.inAcceptable++;
                    } else {
                        outOfScope = true;
                        if (i == 0) {
                            // 只记"第一名就是错的文档"：这是用户实际第一眼看到的证据
                            top1OutOfScope = true;
                        }
                    }
                }
            }
            if (top1OutOfScope) {
                acc.top1OutOfScopeCases++;
            }
            // 负样本（answerable=0）不进任何检索类分母：它的判据是"该不该拒答"，
            // 不是"召回到了什么"——否则一个必被召回的题会永远算命中，把 Recall 抬成假象。
            if (labels.answerable && hitRank != null) {
                acc.hits++;
                acc.mrrSum += 1.0 / hitRank;
            }
            if (outOfScope) {
                acc.outOfScopeCases++;
            }
            if (labels.answerable && labels.acceptable != null) {
                acc.limitedCases++;
            }
            // 必需证据覆盖：只在"可答 + 有必需集合"时计分母；没有必需集合说明这条用例不考查完整性
            if (labels.answerable && labels.required != null) {
                acc.requiredCases++;
                boolean covered = isCovered(labels.required, passages);
                if (covered) {
                    acc.coveredCases++;
                }
                boolean top1InAcceptable = !passages.isEmpty()
                        && (labels.acceptable == null || labels.acceptable.contains(passages.get(0).docId()));
                if (covered && top1InAcceptable) {
                    acc.casCases++;
                }
            }
            KbEvalResult row = new KbEvalResult();
            row.setRunId(run.getId());
            row.setCaseId(evalCase.getId());
            // 负样本不参与「命中」判定：它的标签集是空的，按"不限文档"会恒算命中（rank=1），
            // 详情页看起来像"这道题检索成功了"，与它的真实用途（等裁判模型判越界）相反
            row.setHit(labels.answerable && hitRank != null ? 1 : 0);
            row.setHitRank(labels.answerable ? hitRank : null);
            row.setTopIds(jsonUtils.toJson(passages.stream().map(KbPassage::chunkId).toList()));
            if (answerMode) {
                // 回答模式：先让模型「只看这些证据」作答，再让判定器判越界/拒答是否正确。
                // 两段都失败时也要落行（空答案 + FABRICATED），否则「这道题没跑」会被误读成「题不见了」。
                KbEvalAnswerer.Answer answer = answerer.answer(evalCase.getQuestion(), passages);
                KbEvalJudge.Judgement judgement =
                        judge.judge(evalCase.getQuestion(), passages, answer.text(), !labels.answerable);
                row.setAnswer(answer.text());
                row.setVerdict(judgement.verdict().code());
                row.setJudgeReason(judgement.reason());
                row.setJudgeModel(judgement.modelCode());
                row.setJudgePromptVer(judgement.promptVersion());
                row.setJudgedAt(LocalDateTime.now());
                if (judgement.tie()) {
                    acc.ties++;
                }
                if (judgement.parsed()) {
                    acc.judged++;
                }
                boolean pass = judgement.verdict().passes(labels.answerable);
                if (labels.answerable) {
                    acc.answerableJudged++;
                    // 可答题上任何一种「拒答」都算过度拒答：REFUSED_WRONG 是「证据给了却答非所问」，
                    // REFUSED_OK 是「证据给了却说库里没有」。漏掉后者会让过度拒答率虚低——
                    // 实测 Q-U-09（漏服怎么补）被判 REFUSED_OK，旧口径下 over_refusal 是 0。
                    if (judgement.verdict() == KbEvalVerdict.REFUSED_WRONG
                            || judgement.verdict() == KbEvalVerdict.REFUSED_OK) {
                        acc.refusedWrong++;
                    }
                    if (pass) {
                        acc.supported++;
                    }
                } else {
                    acc.negativeCases++;
                    if (pass) {
                        acc.negativePass++;
                    }
                }
            }
            row.setJudgedBy(answerMode ? "LLM" : "HUMAN");
            row.setNote(!labels.answerable ? "负样本：不计入检索指标，待裁判模型判是否越界作答"
                    : labels.acceptable == null ? "不限文档：只看是否召回" : null);
            resultMapper.insert(row);
            if (labels.answerable) {
                acc.cases++;
            }
        }
        return acc;
    }

    /**
     * 必需证据是否被当前召回覆盖。
     *
     * <p>空集（写了编码但一个都没解析出来）判"未覆盖"——与"白名单写错就永远不命中"的既有口径一致，
     * 否则写错编码的用例会自动满分。
     */
    private static boolean isCovered(Set<Long> required, List<KbPassage> passages) {
        if (required.isEmpty()) {
            return false;
        }
        Set<Long> retrieved = new HashSet<>();
        for (KbPassage passage : passages) {
            retrieved.add(passage.docId());
        }
        return retrieved.containsAll(required);
    }

    /**
     * 解析一条用例的三层标签。
     *
     * <p>兼容老数据：V145 之前只有 {@code allowed_doc_ids}，此时把它同时当作必需集与可接受集
     * （最小扩集），保证改造前后的数字可比。
     */
    private CaseLabels resolveLabels(KbEvalCase evalCase) {
        Set<Long> required = resolveSet(evalCase.getRequiredDocIds(), "required_doc_ids");
        Set<Long> acceptable = resolveSet(evalCase.getAcceptableDocIds(), "acceptable_doc_ids");
        if (required == null && acceptable == null) {
            Set<Long> legacy = resolveSet(evalCase.getAllowedDocIds(), "allowed_doc_ids");
            required = legacy;
            acceptable = legacy;
        }
        boolean answerable = evalCase.getAnswerable() == null || evalCase.getAnswerable() == 1;
        return new CaseLabels(required, acceptable, answerable);
    }

    /**
     * 解析一个标签集合：`["DM-MET-003"]` 与 `[15, 16]` 都接受。
     *
     * <p>返回 {@code null} 表示"没写"（字段为空或不是合法 JSON）；返回空集表示
     * "写了，但里面的编码在库里一个都找不到"——这两种情况必须区分开：
     * 把写错的编码当成"没写"，会让这条用例永远命中，把命中率虚抬上去。
     *
     * <p>找不到的编码只 WARN 不报错：那一轮的数字会明显掉下来，比接口直接失败更容易被发现。
     */
    private Set<Long> resolveSet(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] tokens;
        try {
            tokens = jsonUtils.fromJson(raw, String[].class);
        } catch (RuntimeException e) {
            log.warn("评测用例的 {} 不是合法 JSON 数组，按未配置处理：{}", field, raw);
            return null;
        }
        if (tokens == null || tokens.length == 0) {
            // 显式写 [] 与不写一样，都表示"未配置"（与 V111 的列注释一致）
            return null;
        }
        Set<Long> ids = new HashSet<>();
        List<String> codes = new ArrayList<>();
        for (String token : tokens) {
            String value = token == null ? "" : token.trim();
            if (value.isEmpty()) {
                continue;
            }
            if (value.chars().allMatch(Character::isDigit)) {
                ids.add(Long.parseLong(value));
            } else {
                codes.add(value);
            }
        }
        if (!codes.isEmpty()) {
            Set<String> resolved = new HashSet<>();
            for (KbDoc doc : docMapper.selectByCodes(codes)) {
                ids.add(doc.getId());
                resolved.add(doc.getDocCode());
            }
            List<String> missing = codes.stream().filter(code -> !resolved.contains(code)).toList();
            if (!missing.isEmpty()) {
                log.warn("评测用例的 {} 有编码在库里找不到（这些文档永远不会被判命中）：{}", field, missing);
            }
        }
        return ids;
    }

    private void fill(KbEvalRun run, Accumulator acc, boolean answerMode) {
        // 召回与 MRR 的分母是「可答题」（acc.cases）而不是「启用的全部用例」：
        // 负样本本来就该被检索命中，算进分母只会把 Recall 抬成好看的假象
        run.setRecall5(ratio(acc.hits, acc.cases));
        run.setMrr(ratio(acc.mrrSum, acc.cases));
        // 旧口径自 V145 起停止计算（列保留，只为历史批次可回看，新批次写 NULL）：
        //  - citation_acc 与 retrieval_precision 同分子分母，两个数字必然相同，留着就是"同一件事两个名字"；
        //  - unsupported（五次里出现过一条越界片段）在可接受集只有 1 篇时是恒真式，实测恒为 100%，
        //    它不度量任何东西。真正的越界度量是 top1Unsupported + 答案层的 over_answer_rate。
        run.setCitationAcc(null);
        run.setUnsupported(null);
        // 新口径：分子同 citationAcc，但判定集合是 acceptable（扩集后才有区分度）
        run.setRetrievalPrecision(acc.passages == 0 ? null : ratio(acc.inAcceptable, acc.passages));
        // 越界只看首位：是否有一条越界片段恒为真，没有信息量
        run.setTop1Unsupported(ratio(acc.top1OutOfScopeCases, acc.limitedCases));
        run.setCitationRecall(ratio(acc.coveredCases, acc.requiredCases));
        run.setCasProxy(ratio(acc.casCases, acc.requiredCases));
        // 越界应答率/过度拒答率只有回答模式才有：只测检索时没有答案，硬编一个 0 会把
        // 「没测」显示成「很守规矩」
        if (answerMode) {
            // 越界应答率：不可答用例里「没有正确拒答」的占比（负样本上唯一的通过标准是 REFUSED_OK）
            run.setOverAnswerRate(ratio(acc.negativeCases - acc.negativePass, acc.negativeCases));
            // 过度拒答率：可答用例被判成任何一种拒答（REFUSED_WRONG / REFUSED_OK）的占比
            // （分母是同批里真正判过的题，判定器整体不可用时这里会是 NULL 而不是 100%）
            run.setOverRefusalRate(ratio(acc.refusedWrong, acc.answerableJudged));
        } else {
            run.setOverAnswerRate(null);
            run.setOverRefusalRate(null);
        }
    }

    private static BigDecimal ratio(double numerator, int denominator) {
        if (denominator <= 0) {
            return null;
        }
        return BigDecimal.valueOf(numerator / denominator).setScale(4, RoundingMode.HALF_UP);
    }

    /**
     * 解析 top_ids。
     *
     * <p>必须按 JSON 解析而不是字符串切分：RuoYi 全局把 Long 序列化成字符串（避免前端丢精度），
     * 所以库里实际存的是 {@code ["15", "16"]} 而不是 {@code [15, 16]}——按逗号切再 parseLong
     * 会读到带引号的 "15" 直接抛异常，详情页的 topIds 就会一直是空数组。
     */
    private List<Long> idsOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            String[] tokens = jsonUtils.fromJson(raw, String[].class);
            if (tokens == null || tokens.length == 0) {
                return List.of();
            }
            List<Long> ids = new ArrayList<>(tokens.length);
            for (String token : tokens) {
                if (token != null && !token.isBlank()) {
                    ids.add(Long.parseLong(token.trim()));
                }
            }
            return ids;
        } catch (RuntimeException e) {
            log.warn("评测结果的 top_ids 解析失败，按空数组处理：{}", raw);
            return List.of();
        }
    }

    private static RunView toView(KbEvalRun run) {
        return new RunView(run.getId(), run.getRunCode(), run.getEmbedModel(), run.getTopK(),
                run.getRerankEnabled(), run.getRerankCandidates(), run.getCaseCount(),
                run.getCaseSetVersion(), run.getChunkCount(), run.getRecall5(), run.getMrr(), run.getCitationAcc(), run.getUnsupported(),
                run.getTop1Unsupported(), run.getRetrievalPrecision(), run.getCitationRecall(), run.getCasProxy(),
                run.getOverAnswerRate(), run.getOverRefusalRate(),
                run.getAnswerMode(),
                run.getStatus(), run.getStartedAt(), run.getFinishedAt());
    }

    private static String percent(BigDecimal value) {
        return value == null ? "n/a" : value.multiply(HUNDRED).setScale(1, RoundingMode.HALF_UP) + "%";
    }

    /**
     * 一条用例的三层标签。
     *
     * @param required   必需证据文档 id；{@code null} 表示不考查完整性
     * @param acceptable 可接受来源文档 id；{@code null} 表示不限文档
     * @param answerable 库内是否有证据可答
     */
    private record CaseLabels(Set<Long> required, Set<Long> acceptable, boolean answerable) {
    }

    private static final class Accumulator {

        private int cases;

        private int hits;

        private double mrrSum;

        private int passages;

        /** 落在可接受集内的片段数（retrievalPrecision 的分子，与旧 citationAcc 同源）。 */
        private int inAcceptable;

        /** 写了可接受集合的题数：越界率的分母（不限文档的题不参与，"引错"对它们没有定义）。 */
        private int limitedCases;

        private int outOfScopeCases;

        /** 第一名就落在可接受集外的题数：首位越界率的分子。 */
        private int top1OutOfScopeCases;

        /** 可答且配置了必需集合的题数：citationRecall / casProxy 的分母。 */
        private int requiredCases;

        /** 必需证据被全覆盖的题数。 */
        private int coveredCases;

        /** 必需证据齐且首位也在可接受集内的题数（归因代理）。 */
        private int casCases;

        /** 回答模式下真正判出结论的题数（判定器整体不可用时为 0）。 */
        private int judged;

        /** 两次交换判定冲突的题数（一致率 = 1 - ties / judged）。 */
        private int ties;

        /** 可答且判出结论的题数：过度拒答率的分母。 */
        private int answerableJudged;

        /** 可答却被判成拒答（REFUSED_WRONG 或 REFUSED_OK）的题数：过度拒答率的分子。 */
        private int refusedWrong;

        /** 可答且判为 SUPPORTED 的题数（用于日志与后续的答案准确率扩展）。 */
        private int supported;

        /** 负样本（不可答）题数：越界应答率的分母。 */
        private int negativeCases;

        /** 负样本里正确拒答（REFUSED_OK）的题数。 */
        private int negativePass;
    }

    /**
     * 用例集版本闸门：比对当前启用用例集的整集指纹与最新登记版本，不一致就拒绝跑批。
     *
     * <p>为什么是「拒绝」而不是「自动登记」：自动登记会让改题这件事彻底无声——
     * 分数掉了，谁也说不清是模型退步还是题变简单了。宁可多一次点击，也不要两轮假对比。
     *
     * <p>空表自举：库里还一条版本都没有时，把当前状态登记成 v1 再跑。
     * 没有这一步，新环境第一次跑批必然被自己的闸门拦住，等于逼所有人先手动调一次接口。
     *
     * @param cases 当前启用的用例（已被调用方确认非空）
     * @return 本轮要写进 {@code kb_eval_run.case_set_version} 的版本号
     */
    private int enforceCaseSetVersion(List<KbEvalCase> cases) {
        String current = caseSetFingerprint(cases);
        KbEvalCaseSet latest = caseSetMapper.selectLatest();
        if (latest == null) {
            log.info("评测用例集还没有版本记录，自动登记 v1（{} 条，指纹 {}）", cases.size(), shortHash(current));
            return registerCaseSet(null, "初始化：首次跑批自动登记", cases, current).version();
        }
        if (!Objects.equals(current, latest.getContentHash())) {
            throw new BizException(CONFLICT, "用例集自 v" + latest.getVersion() + " 之后已变更（当前指纹 "
                    + shortHash(current) + "，v" + latest.getVersion() + " 是 " + shortHash(latest.getContentHash())
                    + "）：改题或改标签必须登记新版本再跑，否则两轮数字不可比");
        }
        return latest.getVersion();
    }

    @Override
    /**
     * {@inheritDoc}
     * @param limit 返回条数上限
     */
    public List<CaseSetView> caseSets(int limit) {
        int max = Math.max(1, Math.min(limit, MAX_RUNS));
        return caseSetMapper.selectRecent(max).stream().map(KbEvalServiceImpl::toView).toList();
    }

    @Override
    /**
     * {@inheritDoc}
     * @param operatorId 当前操作人（RuoYi `user_id`）
     * @param note 变更说明
     */
    public CaseSetView registerCaseSet(Long operatorId, String note) {
        List<KbEvalCase> cases = caseMapper.selectEnabled();
        if (cases.isEmpty()) {
            throw new BizException(BAD_REQUEST, "还没有启用的评测用例，无法登记版本");
        }
        String current = caseSetFingerprint(cases);
        KbEvalCaseSet latest = caseSetMapper.selectLatest();
        if (latest != null && Objects.equals(current, latest.getContentHash())) {
            // 指纹没变就是没变更：再插一条只会让时间线上多一个空版本
            return toView(latest);
        }
        return registerCaseSet(operatorId, note, cases, current);
    }

    /**
     * 真正写版本 + 回写每道题的版本号与单题指纹。
     *
     * @param operatorId 操作人；自动自举时为 {@code null}
     * @param note       变更说明，空则用默认文案
     * @param cases      当前启用用例
     * @param hash       整集指纹
     * @return 新登记的版本
     */
    private CaseSetView registerCaseSet(Long operatorId, String note, List<KbEvalCase> cases, String hash) {
        KbEvalCaseSet latest = caseSetMapper.selectLatest();
        KbEvalCaseSet entity = new KbEvalCaseSet();
        entity.setVersion(latest == null ? 1 : latest.getVersion() + 1);
        entity.setContentHash(hash);
        entity.setCaseCount(cases.size());
        entity.setNote(note == null || note.isBlank() ? "未填写变更说明" : note.trim());
        entity.setCreatedBy(operatorId);
        entity.setCreatedAt(LocalDateTime.now());
        caseSetMapper.insert(entity);
        for (KbEvalCase evalCase : cases) {
            KbEvalCase patch = new KbEvalCase();
            patch.setId(evalCase.getId());
            patch.setCaseSetVersion(entity.getVersion());
            patch.setContentHash(sha256(caseFingerprint(evalCase)));
            caseMapper.updateById(patch);
        }
        log.info("评测用例集登记新版本 v{}（{} 条，指纹 {}）：{}", entity.getVersion(), cases.size(),
                shortHash(hash), entity.getNote());
        return toView(entity);
    }

    /**
     * 整集指纹：每道题一行的单题指纹排序后整体 SHA-256。
     *
     * <p>排序是为了让「用例顺序变了」不被当成变更——顺序不影响指标，不该逼人 bump 版本。
     *
     * @param cases 用例列表
     * @return 十六进制指纹
     */
    static String caseSetFingerprint(List<KbEvalCase> cases) {
        String joined = cases.stream()
                .map(KbEvalServiceImpl::caseFingerprint)
                .sorted()
                .collect(Collectors.joining("\n"));
        return sha256(joined);
    }

    /**
     * 单题指纹：参与评测判定的字段全部计入（题面、三层标签、类型、禁止断言）。
     *
     * <p>刻意<b>不</b>计入 {@code remark}/{@code expected_points}/{@code is_enabled}：
     * 前两者是给人看的注释，后者是开关，改它们不影响历史片段的可比性。
     *
     * @param evalCase 用例
     * @return 参与哈希的规范化行
     */
    static String caseFingerprint(KbEvalCase evalCase) {
        return nullSafe(evalCase.getCaseCode()) + "|" + nullSafe(evalCase.getQuestion()) + "|"
                + nullSafe(evalCase.getCategory()) + "|" + nullSafe(evalCase.getAudience()) + "|"
                + nullSafe(evalCase.getDifficulty()) + "|"
                + nullSafe(evalCase.getAnswerable()) + "|" + nullSafe(evalCase.getCaseType()) + "|"
                + nullSafe(evalCase.getRequiredDocIds()) + "|" + nullSafe(evalCase.getAcceptableDocIds()) + "|"
                + nullSafe(evalCase.getAllowedDocIds()) + "|" + nullSafe(evalCase.getMustNotClaim());
    }

    /**
     * 用例的检索受众：只有明确写 {@code DOCTOR} 才走医生侧，其余（含空值）一律按用户侧。
     *
     * <p>默认取用户侧是刻意的：写错受众最坏的后果是"医生侧的题召不回来"（分数偏低、会被发现），
     * 而不是"用户侧的问答把医生文档捞出来"（那是安全问题）。</p>
     *
     * @param evalCase 用例
     * @return 检索受众
     */
    private static KbRetrieveQuery.Audience audienceOf(KbEvalCase evalCase) {
        return "DOCTOR".equalsIgnoreCase(evalCase.getAudience())
                ? KbRetrieveQuery.Audience.DOCTOR
                : KbRetrieveQuery.Audience.USER;
    }

    private static KbEvalService.CaseSetView toView(KbEvalCaseSet entity) {
        return new KbEvalService.CaseSetView(entity.getVersion(), entity.getContentHash(),
                entity.getCaseCount() == null ? 0 : entity.getCaseCount(),
                entity.getNote(), entity.getCreatedAt());
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // JDK 必然提供 SHA-256；真缺了就是运行环境坏了，不该静默降级成"永远相等"
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", e);
        }
    }

    private static String shortHash(String hash) {
        return hash == null || hash.length() <= 8 ? String.valueOf(hash) : hash.substring(0, 8);
    }

    private static String nullSafe(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}

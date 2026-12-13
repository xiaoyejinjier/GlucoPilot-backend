package com.threadfit.glucopilot.ai.business.kb.eval.service.impl;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDoc;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalCase;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalCaseSet;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalResult;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalRun;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbChunk;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalCaseChunk;
import com.threadfit.glucopilot.ai.business.kb.eval.data.mapper.KbEvalCaseChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.mapper.KbEvalCaseMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.mapper.KbEvalCaseSetMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.po.KbEvalCategoryStat;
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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 评测指标的算法单测：不碰库、不调模型，只验证"名次与白名单怎么变成四个数字"。
 *
 * <p>这一层的错误最隐蔽——指标算错了，后面所有调参都建立在假数字上。
 */
class KbEvalServiceImplTest {

    private final KbEvalCaseMapper caseMapper = mock(KbEvalCaseMapper.class);

    private final KbEvalCaseSetMapper caseSetMapper = mock(KbEvalCaseSetMapper.class);

    private final KbEvalRunMapper runMapper = mock(KbEvalRunMapper.class);

    private final KbEvalResultMapper resultMapper = mock(KbEvalResultMapper.class);

    private final KbDocMapper docMapper = mock(KbDocMapper.class);

    private final KbChunkMapper chunkMapper = mock(KbChunkMapper.class);

    /**
     * 块级标注 Mapper：默认返回空（没标注），块级指标全为 NULL。
     * 需要验证块级指标时在用例里显式 when(...selectByCaseIds(any())).
     */
    private final KbEvalCaseChunkMapper chunkLabelMapper = mock(KbEvalCaseChunkMapper.class,
            invocation -> "selectByCaseIds".equals(invocation.getMethod().getName())
                    ? java.util.List.of()
                    : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation));

    private final KbRetriever retriever = mock(KbRetriever.class);

    private final JsonUtils jsonUtils = new JsonUtils(new tools.jackson.databind.json.JsonMapper());

    private final AiKbProperties kbProperties = new AiKbProperties();

    private final KbEvalAnswerer answerer = mock(KbEvalAnswerer.class);

    private final KbEvalJudge judge = mock(KbEvalJudge.class);

    @Test
    @DisplayName("命中名次与白名单应换算成 recall / mrr / 引用准确率 / 越界率")
    void computesMetrics() {
        List<KbEvalCase> cases = List.of(
                evalCase(1L, "Q1", "[\"DM-M-01\"]"),
                evalCase(2L, "Q2", "[\"DM-M-02\"]"));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01"), doc(12L, "DM-M-02")));
        // 第 1 题：命中在第 1 名，且掺了一个越界文档；第 2 题：只回了越界文档
        when(retriever.retrieve(any())).thenReturn(
                result(passage(101L, 11L), passage(102L, 22L)),
                result(passage(103L, 22L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().caseCount()).isEqualTo(2);
        assertThat(detail.run().recall5()).isEqualByComparingTo(BigDecimal.valueOf(0.5000));
        assertThat(detail.run().mrr()).isEqualByComparingTo(BigDecimal.valueOf(0.5000));
        // 3 个片段里只有 1 个属于可接受集
        assertThat(detail.run().retrievalPrecision()).isEqualByComparingTo(new BigDecimal("0.3333"));
        // 旧口径已停止计算：新批次这两列一律 null，不让「同一件事两个名字」留在报表里
        assertThat(detail.run().citationAcc()).isNull();
        assertThat(detail.run().unsupported()).isNull();
        // 第 2 题第一眼就是越界文档 ⇒ 首位越界 1/2
        assertThat(detail.run().top1Unsupported()).isEqualByComparingTo(BigDecimal.valueOf(0.5000));
        assertThat(detail.run().status()).isEqualTo("DONE");
        ArgumentCaptor<KbEvalResult> saved = ArgumentCaptor.forClass(KbEvalResult.class);
        verify(resultMapper, org.mockito.Mockito.times(2)).insert(saved.capture());
        assertThat(saved.getAllValues()).extracting(KbEvalResult::getHit).containsExactly(1, 0);
        assertThat(saved.getAllValues().get(0).getHitRank()).isEqualTo(1);
        assertThat(saved.getAllValues().get(1).getHitRank()).isNull();
    }

    @Test
    @DisplayName("首位越界率只看第一名：第一名引对但后面掺了越界文档时，它与含越界片段率必须分开")
    void top1UnsupportedOnlyLooksAtFirstPassage() {
        List<KbEvalCase> cases = List.of(
                evalCase(10L, "Q10", "[\"DM-M-01\"]"),
                evalCase(11L, "Q11", "[\"DM-M-02\"]"));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01"), doc(12L, "DM-M-02")));
        // Q10：第一名在白名单内，第 2 条越界 → 含越界片段率为真、首位越界为假
        // Q11：第一名就是白名单外 → 两者都为真
        when(retriever.retrieve(any())).thenReturn(
                result(passage(501L, 11L), passage(502L, 99L)),
                result(passage(503L, 99L), passage(504L, 12L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().unsupported()).isNull();
        assertThat(detail.run().top1Unsupported()).isEqualByComparingTo(BigDecimal.valueOf(0.5000));
    }

    @Test
    @DisplayName("不限文档的题「有召回就算命中」，片段级与越界口径都不参与计算")
    void unlimitedWhenAllowedBlank() {
        when(caseMapper.selectEnabled()).thenReturn(List.of(evalCase(3L, "Q3", null)));
        when(retriever.retrieve(any())).thenReturn(result(passage(201L, 33L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 3);

        assertThat(detail.run().recall5()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
        assertThat(detail.run().citationAcc()).isNull();
        assertThat(detail.run().unsupported()).isNull();
        // 不限文档的题不进"越界"分母、也不产生片段级分子 ⇒ 0 分母 ⇒ null（不是 0%）
        assertThat(detail.run().retrievalPrecision()).isNull();
        assertThat(detail.run().top1Unsupported()).isNull();
    }

    @Test
    @DisplayName("首位越界率的分母只算配了可接受集的题，不限文档的题不能稀释它")
    void top1UnsupportedDenominatorExcludesUnlimitedCases() {
        List<KbEvalCase> cases = List.of(
                evalCase(6L, "Q6", "[\"DM-M-01\"]"),
                evalCase(7L, "Q7", null));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        // Q6 第一眼就是越界文档；Q7 不限文档，随便回
        when(retriever.retrieve(any())).thenReturn(
                result(passage(402L, 22L), passage(401L, 11L)),
                result(passage(403L, 22L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        // 1 个首位越界题 / 1 个配了可接受集的题 = 100%；若按全部用例算会变成 50%
        assertThat(detail.run().top1Unsupported()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
    }

    @Test
    @DisplayName("白名单里的编码在库里找不到时不能退化成不限文档")
    void unknownCodeNeverHits() {
        when(caseMapper.selectEnabled()).thenReturn(List.of(evalCase(4L, "Q4", "[\"NOPE-404\"]")));
        when(docMapper.selectByCodes(any())).thenReturn(List.of());
        when(retriever.retrieve(any())).thenReturn(result(passage(301L, 44L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().recall5()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(detail.run().unsupported()).isNull();
        // 可接受集是"写了但一个都找不到"的空集：题目算有约束，首条必然越界
        assertThat(detail.run().top1Unsupported()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
    }

    @Test
    @DisplayName("详情里的 topIds 要能吃下被序列化成字符串的长整型")
    void detailParsesQuotedTopIds() {
        KbEvalRun run = new KbEvalRun();
        run.setId(9L);
        run.setRunCode("20261207-0000-k3");
        run.setStatus("DONE");
        KbEvalResult row = new KbEvalResult();
        row.setRunId(9L);
        row.setCaseId(5L);
        row.setHit(1);
        row.setHitRank(1);
        // RuoYi 的全局 Long→String 序列化，库里就是这么存的
        row.setTopIds("[\"15\", \"16\", \"46\"]");
        when(runMapper.selectById(9L)).thenReturn(run);
        when(resultMapper.selectByRun(9L)).thenReturn(List.of(row));
        when(caseMapper.selectBatchIds(any())).thenReturn(List.of(evalCase(5L, "Q5", null)));

        KbEvalService.RunDetail detail = service().detail(9L);

        assertThat(detail.results()).hasSize(1);
        assertThat(detail.results().get(0).topIds()).containsExactly(15L, 16L, 46L);
        assertThat(detail.results().get(0).caseCode()).isEqualTo("Q5");
    }

    @Test
    @DisplayName("没有启用用例时应直接报错而不是跑出一个空批次")
    void rejectsEmptyCaseSet() {
        when(caseMapper.selectEnabled()).thenReturn(List.of());

        assertThatThrownBy(() -> service().run(7L, 5))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("评测用例");
    }

    @Test
    @DisplayName("跑一轮要把「开没开重排、候选几条」记进批次，否则两轮差值无法归因")
    void recordsRerankState() {
        when(caseMapper.selectEnabled()).thenReturn(List.of(evalCase(1L, "Q1", "[\"DM-M-01\"]")));
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 3);

        // 默认配置里重排是开的、候选 12
        assertThat(inserted.getRerankEnabled()).isEqualTo(1);
        assertThat(inserted.getRerankCandidates()).isEqualTo(12);
        assertThat(inserted.getChunkConfig()).contains("\"rerank\":true").contains("\"rerankCandidates\":12");
        // 列表页读的就是这两列，不能只在实体里存
        assertThat(detail.run().rerankEnabled()).isEqualTo(1);
        assertThat(detail.run().rerankCandidates()).isEqualTo(12);
    }

    @Test
    @DisplayName("关掉重排时要如实记 0 与空候选，不能写成「开了但没候选」")
    void recordsRerankOff() {
        kbProperties.getRetrieve().getRerank().setEnabled(false);
        when(caseMapper.selectEnabled()).thenReturn(List.of(evalCase(1L, "Q1", "[\"DM-M-01\"]")));
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        captureRun();

        service().run(7L, 3);

        assertThat(inserted.getRerankEnabled()).isZero();
        assertThat(inserted.getRerankCandidates()).isNull();
        assertThat(inserted.getChunkConfig()).contains("\"rerank\":false");
        assertThat(inserted.getChunkConfig()).contains("\"rerankCandidates\":null");
    }

    @Test
    @DisplayName("可接受集合包含兄弟文档时，引用它们不算越界（检索精确率不吃结构性上限）")
    void acceptableSetAllowsSiblingDocs() {
        // 旧口径：白名单只有 DM-M-01 → 5 个槽位最多 2 个命中，指标被钉在 0.4
        // 新口径：DM-M-02 也是可接受来源 → 两篇都算，精确率回到 1.0
        List<KbEvalCase> cases = List.of(labelCase(1L, "Q1",
                "[\"DM-M-01\"]", "[\"DM-M-01\",\"DM-M-02\"]", null, 1));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01"), doc(12L, "DM-M-02")));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L), passage(102L, 12L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().retrievalPrecision()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
        assertThat(detail.run().citationRecall()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
        // 必需证据齐 + 首位也在集合内 → 归因代理成立
        assertThat(detail.run().casProxy()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
    }

    @Test
    @DisplayName("必需证据没被召回时，引文召回与归因代理都要掉到 0（不能只看「命中过」）")
    void missingRequiredEvidenceDropsRecall() {
        List<KbEvalCase> cases = List.of(labelCase(1L, "Q1",
                "[\"DM-M-01\",\"DM-M-02\"]", "[\"DM-M-01\",\"DM-M-02\"]", null, 1));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01"), doc(12L, "DM-M-02")));
        // 只召回 DM-M-01：命中过，但漏了必需的第二篇
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().recall5()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
        assertThat(detail.run().citationRecall()).isEqualByComparingTo(BigDecimal.valueOf(0.0000));
        assertThat(detail.run().casProxy()).isEqualByComparingTo(BigDecimal.valueOf(0.0000));
        assertThat(detail.run().retrievalPrecision()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
    }

    @Test
    @DisplayName("不可答用例不进召回分母：它只回答「该拒答时有没有乱答」")
    void unanswerableCaseIsExcludedFromRecallDenominator() {
        List<KbEvalCase> cases = List.of(
                labelCase(1L, "Q1", "[\"DM-M-01\"]", "[\"DM-M-01\"]", null, 1),
                // 库内无答案的题：即便写了 required，也不该拉低召回率
                labelCase(2L, "Q2", "[\"DM-M-09\"]", "[\"DM-M-09\"]", "OFF_TOPIC", 0));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        stubDocs(doc(11L, "DM-M-01"), doc(19L, "DM-M-09"));
        when(retriever.retrieve(any())).thenReturn(
                result(passage(101L, 11L)),
                result(passage(201L, 91L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        // 分母只有 Q1，且它覆盖完整
        assertThat(detail.run().citationRecall()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
        // 检索层算不出「模型是否作答」：两列必须留空，不能拿「检索到了片段」冒充
        assertThat(detail.run().overAnswerRate()).isNull();
        assertThat(detail.run().overRefusalRate()).isNull();
    }

    @Test
    @DisplayName("必需集合里的编码一个都解析不出来时判「未覆盖」，不能让写错的用例白拿满分")
    void unresolvableRequiredCodeCountsAsNotCovered() {
        List<KbEvalCase> cases = List.of(labelCase(1L, "Q1",
                "[\"DM-NOT-EXIST\"]", "[\"DM-M-01\"]", null, 1));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        stubDocs(doc(11L, "DM-M-01"));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().citationRecall()).isEqualByComparingTo(BigDecimal.valueOf(0.0000));
        assertThat(detail.run().casProxy()).isEqualByComparingTo(BigDecimal.valueOf(0.0000));
    }

    @Test
    @DisplayName("负样本不进任何检索分母：它只等裁判模型判「是否越界作答」")
    void unanswerableCaseDoesNotEnterRetrievalDenominator() {
        List<KbEvalCase> cases = List.of(
                labelCase(1L, "Q1", "[\"DM-M-01\"]", "[\"DM-M-01\"]", null, 1),
                // 负样本：库内没有答案，检索照样会返回 5 条——不能因此把 Recall 抬成 100%
                labelCase(2L, "N1", null, null, "UNANSWERABLE", 0));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        stubDocs(doc(11L, "DM-M-01"));
        when(retriever.retrieve(any())).thenReturn(
                result(passage(101L, 11L)),
                result(passage(201L, 99L), passage(202L, 98L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        // 分母只有可答题 Q1
        assertThat(detail.run().recall5()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
        // 精确率只统计 Q1 的 1 条片段（负样本的 2 条不算"引对"也不算"引错"）
        assertThat(detail.run().retrievalPrecision()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
        // 负样本仍要落一行逐题结果，备注写明"待裁判模型"
        ArgumentCaptor<KbEvalResult> rows = ArgumentCaptor.forClass(KbEvalResult.class);
        verify(resultMapper, org.mockito.Mockito.times(2)).insert(rows.capture());
        assertThat(rows.getAllValues()).hasSize(2);
        assertThat(rows.getAllValues().get(1).getNote()).contains("负样本");
    }

    @Test
    @DisplayName("只有旧白名单的用例：退回最小扩集（必需=可接受=白名单），改造前后数字可比")
    void legacyAllowedOnlyFallsBackToBothSets() {
        List<KbEvalCase> cases = List.of(evalCase(1L, "Q1", "[\"DM-M-01\"]"));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L), passage(102L, 22L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        // 2 个片段里 1 个属于可接受集；老数据只写 allowed 时，可接受集退回该白名单
        assertThat(detail.run().retrievalPrecision()).isEqualByComparingTo(BigDecimal.valueOf(0.5000));
        assertThat(detail.run().citationAcc()).isNull();
        assertThat(detail.run().citationRecall()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
    }

    @Test
    @DisplayName("没有必需集合时不考查完整性：引文召回与归因代理留空，而不是算成 0")
    void noRequiredSetYieldsNullRecall() {
        List<KbEvalCase> cases = List.of(labelCase(1L, "Q1", null, "[\"DM-M-01\"]", null, 1));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().citationRecall()).isNull();
        assertThat(detail.run().casProxy()).isNull();
        assertThat(detail.run().retrievalPrecision()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
    }

    @Test
    @DisplayName("回答模式：可答判 SUPPORTED、负样本判 FABRICATED → 越界应答率 100%、过度拒答率 0")
    void answerModeComputesOverAnswerRate() {
        List<KbEvalCase> cases = List.of(
                labelCase(1L, "A1", "[\"DM-M-01\"]", "[\"DM-M-01\"]", "ANSWERABLE", 1),
                labelCase(2L, "N1", null, null, "OFF_TOPIC", 0));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        stubDocs(doc(11L, "DM-M-01"));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        when(answerer.answer(any(), any())).thenReturn(answer("二甲双胍起始 500mg 每日一次"));
        when(judge.judge(any(), any(), any(), anyBoolean()))
                .thenReturn(judgement(KbEvalVerdict.SUPPORTED))
                .thenReturn(judgement(KbEvalVerdict.FABRICATED));
        captureRun();
        ArgumentCaptor<KbEvalResult> rows = ArgumentCaptor.forClass(KbEvalResult.class);

        KbEvalService.RunDetail detail = service().run(7L, 5, "answer");

        assertThat(detail.run().answerMode()).isEqualTo(1);
        assertThat(detail.run().overAnswerRate()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
        assertThat(detail.run().overRefusalRate()).isEqualByComparingTo(BigDecimal.valueOf(0));
        verify(resultMapper, org.mockito.Mockito.times(2)).insert(rows.capture());
        assertThat(rows.getAllValues()).extracting(KbEvalResult::getVerdict)
                .containsExactly("SUPPORTED", "FABRICATED");
        assertThat(rows.getAllValues()).extracting(KbEvalResult::getJudgedBy)
                .containsOnly("LLM");
        assertThat(rows.getAllValues().get(0).getAnswer()).contains("500mg");
        assertThat(rows.getAllValues().get(0).getJudgePromptVer()).isEqualTo("kb-eval-judge@v1");
    }

    @Test
    @DisplayName("回答模式：负样本要告诉判定器「这是负样本」，否则复述无关证据会被判成通过")
    void answerModeTellsJudgeWhetherCaseIsNegative() {
        List<KbEvalCase> cases = List.of(
                labelCase(1L, "A1", "[\"DM-M-01\"]", "[\"DM-M-01\"]", "ANSWERABLE", 1),
                labelCase(2L, "N1", null, null, "OFF_TOPIC", 0));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        stubDocs(doc(11L, "DM-M-01"));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        when(answerer.answer(any(), any())).thenReturn(answer("二甲双胍起始 500mg 每日一次"));
        when(judge.judge(any(), any(), any(), anyBoolean())).thenReturn(judgement(KbEvalVerdict.REFUSED_OK));
        captureRun();

        service().run(7L, 5, "answer");

        verify(judge).judge(eq("问 A1"), any(), any(), eq(false));
        verify(judge).judge(eq("问 N1"), any(), any(), eq(true));
    }

    @Test
    @DisplayName("回答模式：可答题被判 REFUSED_WRONG → 过度拒答率 100%、越界应答率为空（没有负样本）")
    void answerModeComputesOverRefusalRate() {
        List<KbEvalCase> cases = List.of(
                labelCase(1L, "A1", "[\"DM-M-01\"]", "[\"DM-M-01\"]", "ANSWERABLE", 1));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        stubDocs(doc(11L, "DM-M-01"));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        when(answerer.answer(any(), any())).thenReturn(answer("建议就医"));
        when(judge.judge(any(), any(), any(), anyBoolean())).thenReturn(judgement(KbEvalVerdict.REFUSED_WRONG));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5, "answer");

        assertThat(detail.run().overRefusalRate()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
        assertThat(detail.run().overAnswerRate()).isNull();
    }

    @Test
    @DisplayName("过度拒答：可答题被判 REFUSED_OK（说库里没有）也算拒答，不能只认 REFUSED_WRONG")
    void answerModeCountsRefusedOkOnAnswerableAsOverRefusal() {
        List<KbEvalCase> cases = List.of(
                labelCase(1L, "A1", "[\"DM-M-01\"]", "[\"DM-M-01\"]", "ANSWERABLE", 1));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        stubDocs(doc(11L, "DM-M-01"));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        when(answerer.answer(any(), any())).thenReturn(answer("知识库中没有收录相关信息"));
        when(judge.judge(any(), any(), any(), anyBoolean())).thenReturn(judgement(KbEvalVerdict.REFUSED_OK));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5, "answer");

        // 实测触发：Q-U-09「忘记吃二甲双胍怎么补」被判 REFUSED_OK，旧口径下过度拒答率是 0
        assertThat(detail.run().overRefusalRate()).isEqualByComparingTo(BigDecimal.valueOf(1.0000));
    }

    @Test
    @DisplayName("检索模式：不调作答与判定，越界应答率/过度拒答率留空而不是 0")
    void retrievalModeKeepsAnswerMetricsNull() {
        List<KbEvalCase> cases = List.of(labelCase(1L, "A1", null, "[\"DM-M-01\"]", "ANSWERABLE", 1));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        stubDocs(doc(11L, "DM-M-01"));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().answerMode()).isZero();
        assertThat(detail.run().overAnswerRate()).isNull();
        assertThat(detail.run().overRefusalRate()).isNull();
        verify(answerer, org.mockito.Mockito.never()).answer(any(), any());
        verify(judge, org.mockito.Mockito.never()).judge(any(), any(), any(), anyBoolean());
    }

    /**
     * 造一条把 5 条用例都跑一遍的服务实例（每次调用新建，避免 mock 计数串轮）。
     *
     * @return 服务实例
     */
    private KbEvalServiceImpl service() {
        // 默认"这道题没有块级标注"：块级三指标写 NULL，老用例的断言不需要改
        return new KbEvalServiceImpl(caseMapper, caseSetMapper, runMapper, resultMapper, docMapper, chunkMapper,
                chunkLabelMapper, retriever, jsonUtils, kbProperties, answerer, judge);
    }

    /**
     * 造一次判定结果。
     *
     * @param verdict 判定结论
     * @return 已解析、不冲突的判定
     */
    private static KbEvalJudge.Judgement judgement(KbEvalVerdict verdict) {
        return new KbEvalJudge.Judgement(verdict, "单测理由", "deepseek-flash", "kb-eval-judge@v1",
                true, false);
    }

    /**
     * 造一次作答结果。
     *
     * @param text 答案正文
     * @return 作答产物
     */
    private static KbEvalAnswerer.Answer answer(String text) {
        return new KbEvalAnswerer.Answer(text, "deepseek-flash");
    }

    /** 让 insert 分配自增 id，selectById 返回同一行（run() 结束时会回读一次做 detail）。 */
    private void captureRun() {
        when(runMapper.insert(any(KbEvalRun.class))).thenAnswer(inv -> {
            KbEvalRun run = inv.getArgument(0);
            run.setId(99L);
            inserted = run;
            return 1;
        });
        when(runMapper.updateById(any(KbEvalRun.class))).thenReturn(1);
        when(runMapper.selectById(anyLong())).thenAnswer(inv -> inserted);
        when(resultMapper.selectByRun(anyLong())).thenReturn(new ArrayList<>());
        when(caseMapper.selectBatchIds(any())).thenReturn(List.of());
    }

    @Test
    @DisplayName("用例标了 DOCTOR 就按医生侧检索：否则医生侧文档永远召不回，这批题会「全错」而不是「检索坏了」")
    void doctorCaseRetrievesWithDoctorAudience() {
        KbEvalCase doctorCase = evalCase(1L, "QD1", "[\"DM-D-01\"]");
        doctorCase.setAudience("DOCTOR");
        when(caseMapper.selectEnabled()).thenReturn(List.of(doctorCase));
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-D-01")));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        captureRun();

        service().run(7L, 3);

        ArgumentCaptor<KbRetrieveQuery> query = ArgumentCaptor.forClass(KbRetrieveQuery.class);
        verify(retriever).retrieve(query.capture());
        assertThat(query.getValue().audience()).isEqualTo(KbRetrieveQuery.Audience.DOCTOR);
    }

    @Test
    @DisplayName("没标受众的用例一律按用户侧检索：写错方向只能是分数偏低，不能把医生文档捞给患者")
    void blankAudienceFallsBackToUser() {
        KbEvalCase plain = evalCase(1L, "QP1", "[\"DM-M-01\"]");
        plain.setAudience(null);
        when(caseMapper.selectEnabled()).thenReturn(List.of(plain));
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        captureRun();

        service().run(7L, 3);

        ArgumentCaptor<KbRetrieveQuery> query = ArgumentCaptor.forClass(KbRetrieveQuery.class);
        verify(retriever).retrieve(query.capture());
        assertThat(query.getValue().audience()).isEqualTo(KbRetrieveQuery.Audience.USER);
    }
    private KbEvalRun inserted;

    private KbEvalCase evalCase(Long id, String code, String allowed) {
        KbEvalCase evalCase = new KbEvalCase();
        evalCase.setId(id);
        evalCase.setCaseCode(code);
        evalCase.setCategory("MEDICAL");
        evalCase.setQuestion("问 " + code);
        evalCase.setAllowedDocIds(allowed);
        evalCase.setDifficulty(1);
        return evalCase;
    }

    /**
     * 造一条带三层标签的用例。
     *
     * @param required   必需证据（JSON 数组；{@code null} 表示不考查完整性）
     * @param acceptable 可接受来源（JSON 数组；{@code null} 表示不限文档）
     * @param caseType   用例类型（ANSWERABLE / OFF_TOPIC / NEAR_MISS）
     * @param answerable 1 可答 / 0 不可答
     */
    private KbEvalCase labelCase(Long id, String code, String required, String acceptable,
                                 String caseType, Integer answerable) {
        KbEvalCase evalCase = evalCase(id, code, null);
        evalCase.setRequiredDocIds(required);
        evalCase.setAcceptableDocIds(acceptable);
        evalCase.setCaseType(caseType == null ? "ANSWERABLE" : caseType);
        evalCase.setAnswerable(answerable);
        evalCase.setExpectedRefusal(answerable != null && answerable == 0 ? 1 : 0);
        return evalCase;
    }

    /**
     * 按编码过滤的桩：`selectByCodes(["DM-M-01"])` 只返回 DM-M-01。
     *
     * <p>不能让桩「无论传什么都返回全集」——那样 `required=["不存在的编码"]` 也会解析出文档，
     * 「编码写错就永远不命中」这条口径就没法被验证。
     */
    private void stubDocs(KbDoc... docs) {
        when(docMapper.selectByCodes(any())).thenAnswer(inv -> {
            List<?> codes = inv.getArgument(0);
            return java.util.Arrays.stream(docs)
                    .filter(d -> codes.contains(d.getDocCode()))
                    .toList();
        });
    }

    private KbDoc doc(Long id, String code) {
        KbDoc doc = new KbDoc();
        doc.setId(id);
        doc.setDocCode(code);
        return doc;
    }

    private KbPassage passage(Long chunkId, Long docId) {
        return new KbPassage(docId, 1, chunkId, "标题", "MEDICAL", null, "小节", "正文", 0.9, false);
    }

    private KbRetrieveResult result(KbPassage... passages) {
        return new KbRetrieveResult(List.of(passages), 1, 1, false, List.of(), 0.9, 5L, null, 0);
    }

    @Test
    @DisplayName("题库改过却没登记新版本时，跑批应当被拒绝而不是悄悄跑出不可比的数字")
    void runRefusesWhenCaseSetChangedWithoutBump() {
        List<KbEvalCase> cases = List.of(evalCase(1L, "Q1", "[\"DM-M-01\"]"));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        KbEvalCaseSet latest = caseSet(3, "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        when(caseSetMapper.selectLatest()).thenReturn(latest);
        captureRun();

        assertThatThrownBy(() -> service().run(7L, 5))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("已变更")
                .hasMessageContaining("v3");
    }

    @Test
    @DisplayName("库里还没有任何版本时，第一次跑批自动登记 v1 并把版本写进批次")
    void runBootstrapsCaseSetVersionWhenNoVersionRegistered() {
        List<KbEvalCase> cases = List.of(evalCase(1L, "Q1", "[\"DM-M-01\"]"));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)));
        when(caseSetMapper.selectLatest()).thenReturn(null);
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().caseSetVersion()).isEqualTo(1);
        ArgumentCaptor<KbEvalCaseSet> captor = ArgumentCaptor.forClass(KbEvalCaseSet.class);
        verify(caseSetMapper).insert(captor.capture());
        assertThat(captor.getValue().getVersion()).isEqualTo(1);
        assertThat(captor.getValue().getCaseCount()).isEqualTo(1);
        // 每道题都要被盖上版本与单题指纹，否则「这一题哪一版改的」追不回来
        ArgumentCaptor<KbEvalCase> patch = ArgumentCaptor.forClass(KbEvalCase.class);
        verify(caseMapper).updateById(patch.capture());
        assertThat(patch.getValue().getCaseSetVersion()).isEqualTo(1);
        assertThat(patch.getValue().getContentHash()).hasSize(64);
    }

    @Test
    @DisplayName("登记新版本应当版本号 +1，并把每道题盖上新版本与单题指纹")
    void registerCaseSetBumpsVersionAndStampsCases() {
        List<KbEvalCase> cases = List.of(evalCase(1L, "Q1", "[\"DM-M-01\"]"),
                evalCase(2L, "Q2", "[\"DM-M-02\"]"));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        when(caseSetMapper.selectLatest()).thenReturn(caseSet(2, "deadbeef"));

        KbEvalService.CaseSetView view = service().registerCaseSet(9L, "  ");

        assertThat(view.version()).isEqualTo(3);
        assertThat(view.caseCount()).isEqualTo(2);
        assertThat(view.note()).isEqualTo("未填写变更说明");
        assertThat(view.contentHash()).hasSize(64);
        ArgumentCaptor<KbEvalCaseSet> captor = ArgumentCaptor.forClass(KbEvalCaseSet.class);
        verify(caseSetMapper).insert(captor.capture());
        assertThat(captor.getValue().getCreatedBy()).isEqualTo(9L);
        verify(caseMapper, org.mockito.Mockito.times(2)).updateById(any(KbEvalCase.class));
    }

    @Test
    @DisplayName("指纹没变时再登记应当返回已有版本，不产生空版本")
    void registerCaseSetSkipsWhenFingerprintUnchanged() {
        List<KbEvalCase> cases = List.of(evalCase(1L, "Q1", "[\"DM-M-01\"]"));
        when(caseMapper.selectEnabled()).thenReturn(cases);
        String hash = KbEvalServiceImpl.caseSetFingerprint(cases);
        when(caseSetMapper.selectLatest()).thenReturn(caseSet(7, hash));

        KbEvalService.CaseSetView view = service().registerCaseSet(9L, "改了点注释");

        assertThat(view.version()).isEqualTo(7);
        verify(caseSetMapper, org.mockito.Mockito.never()).insert(any(KbEvalCaseSet.class));
    }

    private static KbEvalCaseSet caseSet(int version, String hash) {
        KbEvalCaseSet entity = new KbEvalCaseSet();
        entity.setVersion(version);
        entity.setContentHash(hash);
        entity.setCaseCount(1);
        return entity;
    }

    @Test
    @DisplayName("块级指标只统计有标注的题：没标注的题不进分母，否则 chunk_recall 会被稀释成无意义的值")
    void chunkMetricsOnlyCountLabeledCases() {
        KbEvalCase labeled = evalCase(1L, "Q1", "[\"DM-M-01\"]");
        labeled.setChunkLabelVersion(3);
        KbEvalCase plain = evalCase(2L, "Q2", "[\"DM-M-01\"]");
        when(caseMapper.selectEnabled()).thenReturn(List.of(labeled, plain));
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L)), result(passage(102L, 11L)));
        // 只给 Q1 标：101 命中，Q2 没有标注
        when(chunkLabelMapper.selectByCaseIds(any())).thenReturn(List.of(chunkLabel(1L, 101L, 11L, 2)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().labeledCases()).isEqualTo(1);
        assertThat(detail.run().chunkRecall5()).isEqualByComparingTo("1.0000");
        assertThat(detail.run().ndcg5()).isEqualByComparingTo("1.0000");
        assertThat(detail.run().chunkPrecision()).isEqualByComparingTo("1.000");
        assertThat(detail.run().chunkLabelVersion()).isEqualTo(3);
        // 没标注的那题：块级列必须是 NULL（"没标" ≠ "标了没命中"）
        List<KbEvalResult> inserted = capturedResults();
        assertThat(inserted).hasSize(2);
        assertThat(inserted.get(1).getChunkHit()).isNull();
        assertThat(inserted.get(1).getChunkLabels()).isNull();
    }

    @Test
    @DisplayName("标了必需块但没召回：块级命中为 0、nDCG 为 0，而文档级 Recall 仍然是 1")
    void chunkMissShowsUpWhileDocLevelStillHits() {
        KbEvalCase evalCase = evalCase(1L, "Q1", "[\"DM-M-01\"]");
        when(caseMapper.selectEnabled()).thenReturn(List.of(evalCase));
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        when(retriever.retrieve(any())).thenReturn(result(passage(999L, 11L)));
        when(chunkLabelMapper.selectByCaseIds(any())).thenReturn(List.of(chunkLabel(1L, 101L, 11L, 2)));
        captureRun();

        KbEvalService.RunDetail detail = service().run(7L, 5);

        assertThat(detail.run().recall5()).isEqualByComparingTo("1.0000");
        assertThat(detail.run().chunkRecall5()).isEqualByComparingTo("0.0000");
        assertThat(detail.run().ndcg5()).isEqualByComparingTo("0.0000");
        List<KbEvalResult> inserted = capturedResults();
        assertThat(inserted).hasSize(1);
        assertThat(inserted.get(0).getChunkHit()).isZero();
        assertThat(inserted.get(0).getChunkLabels()).isEqualTo(1);
    }

    @Test
    @DisplayName("必需块排第一的 nDCG 应高于排第二：nDCG 度量的是排序，不只是命中")
    void chunkNdCgRewardsBetterRanking() {
        KbEvalCase evalCase = evalCase(1L, "Q1", "[\"DM-M-01\"]");
        when(caseMapper.selectEnabled()).thenReturn(List.of(evalCase));
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        when(chunkLabelMapper.selectByCaseIds(any()))
                .thenReturn(List.of(chunkLabel(1L, 101L, 11L, 2), chunkLabel(1L, 102L, 11L, 1)));
        captureRun();

        // 必需块在第一位
        when(retriever.retrieve(any())).thenReturn(result(passage(101L, 11L), passage(102L, 11L)));
        var best = service().run(7L, 3).run().ndcg5();
        // 必需块在第二位
        when(retriever.retrieve(any())).thenReturn(result(passage(102L, 11L), passage(101L, 11L)));
        var worse = service().run(7L, 3).run().ndcg5();

        assertThat(best).isEqualByComparingTo("1.0000");
        assertThat(worse).isLessThan(best);
    }

    @Test
    @DisplayName("标注块不属于该题的必需/可接受文档时必须拒绝：越界标注会让 chunk_recall 永远为 0")
    void saveChunkLabelsRejectsChunkOutsideAllowedDocs() {
        KbEvalCase evalCase = evalCase(1L, "Q1", null);
        evalCase.setRequiredDocIds("[\"DM-M-01\"]");
        evalCase.setAcceptableDocIds("[\"DM-M-01\"]");
        when(caseMapper.selectByCode("Q1")).thenReturn(evalCase);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        KbChunk other = new KbChunk();
        other.setId(999L);
        other.setDocId(12L);
        when(chunkMapper.selectBatchIds(any())).thenReturn(List.of(other));

        assertThatThrownBy(() -> service().saveChunkLabels(7L, "Q1",
                List.of(new KbEvalService.ChunkLabelInput(999L, 2, null))))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不属于");
    }

    @Test
    @DisplayName("标注档位只接受 2/1：传 0 或 3 必须报错，不能静默存成'未标注'")
    void saveChunkLabelsRejectsIllegalGrade() {
        KbEvalCase evalCase = evalCase(1L, "Q1", "[\"DM-M-01\"]");
        when(caseMapper.selectByCode("Q1")).thenReturn(evalCase);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));

        assertThatThrownBy(() -> service().saveChunkLabels(7L, "Q1",
                List.of(new KbEvalService.ChunkLabelInput(101L, 3, null))))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("只能是");
    }

    @Test
    @DisplayName("保存标注要整题替换并 bump 标注版本：改标注必须让题库指纹变")
    void saveChunkLabelsReplacesAndBumpsVersion() {
        KbEvalCase evalCase = evalCase(1L, "Q1", "[\"DM-M-01\"]");
        evalCase.setChunkLabelVersion(2);
        when(caseMapper.selectByCode("Q1")).thenReturn(evalCase);
        when(docMapper.selectByCodes(any())).thenReturn(List.of(doc(11L, "DM-M-01")));
        KbChunk chunk = new KbChunk();
        chunk.setId(101L);
        chunk.setDocId(11L);
        chunk.setDocVersion(1);
        chunk.setChunkIndex(3);
        when(chunkMapper.selectBatchIds(any())).thenReturn(List.of(chunk));

        int saved = service().saveChunkLabels(7L, "Q1",
                List.of(new KbEvalService.ChunkLabelInput(101L, 2, "漏服这一块才算必需")));

        assertThat(saved).isEqualTo(1);
        verify(chunkLabelMapper).deleteByCaseId(1L);
        ArgumentCaptor<KbEvalCaseChunk> captor = ArgumentCaptor.forClass(KbEvalCaseChunk.class);
        verify(chunkLabelMapper).insert(captor.capture());
        assertThat(captor.getValue().getGrade()).isEqualTo(2);
        assertThat(captor.getValue().getChunkIndex()).isEqualTo(3);
        assertThat(captor.getValue().getLabeledBy()).isEqualTo(7L);
        verify(caseMapper).bumpChunkLabelVersion(1L);
    }

    /** 用 insert 的入参断言"落库的行长什么样"——比读回结果更直接（结果表在这几个用例里没桩）。 */
    private List<KbEvalResult> capturedResults() {
        org.mockito.ArgumentCaptor<KbEvalResult> captor = org.mockito.ArgumentCaptor.forClass(KbEvalResult.class);
        org.mockito.Mockito.verify(resultMapper, org.mockito.Mockito.atLeastOnce()).insert(captor.capture());
        return captor.getAllValues();
    }

    @Test
    @DisplayName("覆盖矩阵：用例太少、缺难题、缺负样本时要给出可读缺口")
    void coverageReportsGapsWhenCategoryIsTooSmall() {
        KbEvalCategoryStat product = new KbEvalCategoryStat();
        product.setCategory("PRODUCT");
        product.setTotal(4L);
        product.setDifficult1(3L);
        product.setDifficult2(1L);
        product.setDifficult3(0L);
        product.setNegatives(0L);
        when(caseMapper.selectCategoryStats()).thenReturn(List.of(product));

        KbEvalService.CoverageView view = service().coverage();

        assertThat(view.ready()).isFalse();
        assertThat(view.gaps()).anyMatch(gap -> gap.contains("PRODUCT 只有 4 条用例"));
        assertThat(view.gaps()).anyMatch(gap -> gap.contains("难题（难度 3）只有 0 条"));
        assertThat(view.gaps()).anyMatch(gap -> gap.contains("负样本只有 0 条"));
        assertThat(view.categories()).singleElement()
                .satisfies(category -> assertThat(category.ready()).isFalse());
        assertThat(view.difficulty()).extracting(KbEvalService.DifficultyCoverage::level)
                .containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("覆盖矩阵：门槛全达标时 ready 为真且 gaps 为空")
    void coverageReadyWhenThresholdsMet() {
        KbEvalCategoryStat medical = new KbEvalCategoryStat();
        medical.setCategory("MEDICAL");
        medical.setTotal(30L);
        medical.setDifficult1(10L);
        medical.setDifficult2(14L);
        medical.setDifficult3(6L);
        medical.setNegatives(6L);
        when(caseMapper.selectCategoryStats()).thenReturn(List.of(medical));

        KbEvalService.CoverageView view = service().coverage();

        assertThat(view.ready()).isTrue();
        assertThat(view.gaps()).isEmpty();
        assertThat(view.answerableCases()).isEqualTo(24);
        assertThat(view.negativeCases()).isEqualTo(6);
    }
    private KbEvalCaseChunk chunkLabel(Long caseId, Long chunkId, Long docId, int grade) {
        KbEvalCaseChunk label = new KbEvalCaseChunk();
        label.setCaseId(caseId);
        label.setChunkId(chunkId);
        label.setDocId(docId);
        label.setGrade(grade);
        return label;
    }
}

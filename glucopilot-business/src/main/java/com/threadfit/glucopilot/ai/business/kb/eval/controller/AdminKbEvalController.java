package com.threadfit.glucopilot.ai.business.kb.eval.controller;

import com.ruoyi.common.utils.SecurityUtils;
import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.ai.business.kb.eval.dto.KbEvalRunRequest;
import com.threadfit.glucopilot.ai.business.kb.eval.service.KbEvalService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 知识库评测接口（管理端）。
 *
 * <p>为什么不塞进 {@code AdminKbController}：那个类是"文档生命周期"（上传/修订/审阅/发布），
 * 评测是"衡量这条链路好不好"的旁路，混在一起会让权限与职责都变模糊——
 * 评测只需要 {@code ai:kb:admin}（和发布同级），不参与任何写入业务的判断。
 */
@Tag(name = "AI 知识库评测")
@RestController
@RequestMapping("/admin/v1/ai/kb/eval")
@RequiredArgsConstructor
    /**
     * <p>评测接口：跑一次检索层评测、查看历史运行、查看某次运行的逐题明细。</p>
     * <p>统一用 {@code ai:kb:admin}：评测会消耗真实模型调用（重排/改写），
     * 不该让只读账号随手触发。</p>
     */
public class AdminKbEvalController {

    /** 不传 topK 时的默认条数：与页面下拉框的默认值保持一致。 */
    private static final int DEFAULT_TOP_K = 5;

    private final KbEvalService evalService;

    /** 跑一轮。同步执行：几十条用例、每轮 1~2 秒，异步反而要处理"跑完了吗"。 */
    @Operation(summary = "跑一轮知识库评测")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @PostMapping("/runs")
    /**
     * 跑一次评测：对全部启用用例各检索一遍，算四个指标并落库。
     *
     * <p>参数位置两个都收：{@code ?topK=3} 与 {@code {"topK":3}}。之所以两份都留，
     * 是因为最初只认 query 参数，用 JSON body 调用的脚本会被静默忽略、按默认 5 跑完整轮——
     * 那种"跑出来了但不是你要的那轮"比报错难查得多。body 优先，其次 query，都没有按 5。</p>
     *
     * @param topK query 参数形式的返回条数（可缺省）
     * @param body  请求体形式的返回条数（可缺省；非空时优先）
     * @param mode 作答模式：{@code retrieval}（默认，只测检索）或 {@code answer}（逐例生成答案并判定）。
     *             回答模式一轮约 3 倍上游调用（作答 1 次 + 判定 2 次），必须显式选择，不默认开启。
     * @return 本次运行的指标与逐题结果
     */
    public ApiResponse<?> run(@RequestParam(required = false) Integer topK,
                              @RequestParam(required = false) String mode,
                              @RequestBody(required = false) KbEvalRunRequest body) {
        Integer fromBody = body == null ? null : body.topK();
        int limit = fromBody != null ? fromBody : topK != null ? topK : DEFAULT_TOP_K;
        String fromBodyMode = body == null ? null : body.mode();
        String effectiveMode = fromBodyMode != null ? fromBodyMode : mode;
        return ApiResponse.ok(evalService.run(SecurityUtils.getUserId(), limit, effectiveMode));
    }

    @Operation(summary = "最近的评测批次")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @GetMapping("/runs")
    /**
     * 查看最近的运行记录（不含逐题明细）。
     * @return 运行列表，最新在前
     * @param limit 返回条数上限（调用方需保证已夹取到合法区间）
     */
    public ApiResponse<?> recent(@RequestParam(defaultValue = "10") int limit) {
        List<KbEvalService.RunView> runs = evalService.recent(limit);
        return ApiResponse.ok(runs);
    }

    @Operation(summary = "某一轮评测的逐条结果")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @GetMapping("/runs/{runId}")
    /**
     * 查看某次运行的逐题明细（问题、命中与否、名次、topK 的 chunkId 列表）。
     * @return 运行信息与逐题结果
     * @param runId 评测批次 ID（`kb_eval_run.id`）
     */
    public ApiResponse<?> detail(@PathVariable Long runId) {
        return ApiResponse.ok(evalService.detail(runId));
    }

    @Operation(summary = "最近登记的用例集版本")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @GetMapping("/case-sets")
    /**
     * 查看用例集的版本时间线（最新在前）。
     *
     * <p>页面上要能回答「这一轮跑的是哪一版题库」，否则改题与能力变化分不开。</p>
     *
     * @param limit 返回条数上限（默认 20）
     * @return 版本列表
     */
    public ApiResponse<?> caseSets(@RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(evalService.caseSets(limit));
    }

    @Operation(summary = "把当前用例集登记成新版本")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @PostMapping("/case-sets")
    /**
     * 登记一个新版本：改过题面 / 白名单 / {@code must_not_claim} 之后必须调一次，否则跑批会被闸门拒绝。
     *
     * <p>幂等：指纹与最新版本一致时直接返回已有版本，不产生空版本。</p>
     *
     * @param body 变更说明（可缺省）
     * @return 登记后的版本
     */
    public ApiResponse<?> registerCaseSet(@RequestBody(required = false) CaseSetNoteRequest body) {
        String note = body == null ? null : body.note();
        return ApiResponse.ok(evalService.registerCaseSet(SecurityUtils.getUserId(), note));
    }

    /**
     * 登记版本的请求体。
     *
     * @param note 变更说明（改了什么、为什么改）
     */
    public record CaseSetNoteRequest(String note) {
    }

    @Operation(summary = "块级标注工作台：候选块 + 当前标注 + 本轮召回")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @GetMapping("/cases/{caseCode}/chunks")
    /**
     * 取一道题的标注工作台数据。
     *
     * <p>会现跑一次检索：把"检索实际选中了哪几块"和"人标的是哪几块"放在一起，
     * 才能一眼看出"是标注不对"还是"排序不对"。</p>
     *
     * @param caseCode 用例编码（如 {@code Q-U-09}）
     * @return 候选块、当前标注、本轮 topK
     */
    public ApiResponse<?> chunkLabels(@PathVariable String caseCode) {
        return ApiResponse.ok(evalService.chunkLabelView(caseCode));
    }

    @Operation(summary = "保存一道题的块级标注（整题替换）")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @PostMapping("/cases/{caseCode}/chunks")
    /**
     * 整题替换标注。
     *
     * <p>保存后会 bump 该题的 {@code chunk_label_version}，下一次跑批会被题库闸门拦下——
     * 这是有意的：标了准，历史数字就不能再直接拿来比。</p>
     *
     * @param caseCode 用例编码
     * @param body     新标注列表；空列表表示清空
     * @return 写入行数
     */
    public ApiResponse<?> saveChunkLabels(@PathVariable String caseCode,
                                          @RequestBody(required = false) ChunkLabelRequest body) {
        List<KbEvalService.ChunkLabelInput> labels = body == null || body.labels() == null
                ? List.of()
                : body.labels().stream()
                        .map(item -> new KbEvalService.ChunkLabelInput(item.chunkId(), item.grade(), item.note()))
                        .toList();
        return ApiResponse.ok(evalService.saveChunkLabels(SecurityUtils.getUserId(), caseCode, labels));
    }

    @Operation(summary = "块级标注进度")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @GetMapping("/label-progress")
    /**
     * 标注进度：可答题数 / 已标注题数 / 标注行数 / 过期标注数。
     *
     * <p>过期标注要显式暴露（块被重新切过、{@code chunk_id} 已不存在）：
     * 它们不会报错，只会让某道题的块级指标永久为 0，看起来像"检索退步了"。</p>
     *
     * @return 进度
     */
    public ApiResponse<?> labelProgress() {
        return ApiResponse.ok(evalService.labelProgress());
    }

    @Operation(summary = "评测集覆盖矩阵")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @GetMapping("/coverage")
    /**
     * 评测集覆盖：类别 × 难度、题型 × 可否作答、语料规模，以及未达标项。
     *
     * <p>指标好看不等于评测集够用——一个只有简单题、没有负样本的集子会把任何系统都测成满分。
     * 这个接口把「够不够」的判定固化成门槛（每类别 ≥20 题、难度 3 ≥3 条且占比 ≥10%、负样本 ≥5 条），
     * 未达标时 {@code ready=false} 并把缺口说成人话。</p>
     *
     * @return 覆盖矩阵
     */
    public ApiResponse<?> coverage() {
        return ApiResponse.ok(evalService.coverage());
    }

    /**
     * 保存标注的请求体。
     *
     * @param labels 标注列表；空表示清空该题
     */
    public record ChunkLabelRequest(List<Item> labels) {

        /**
         * 一条标注。
         *
         * @param chunkId 块 ID
         * @param grade   2 必需 / 1 可替代
         * @param note    备注（可缺省）
         */
        public record Item(Long chunkId, Integer grade, String note) {
        }
    }
}

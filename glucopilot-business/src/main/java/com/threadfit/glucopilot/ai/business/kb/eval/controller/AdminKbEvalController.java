package com.threadfit.glucopilot.ai.business.kb.eval.controller;

import com.ruoyi.common.utils.SecurityUtils;
import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.ai.business.kb.eval.service.KbEvalService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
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

    private final KbEvalService evalService;

    /** 跑一轮。同步执行：几十条用例、每轮 1~2 秒，异步反而要处理"跑完了吗"。 */
    @Operation(summary = "跑一轮知识库评测")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @PostMapping("/runs")
    /**
     * 跑一次评测：对全部启用用例各检索一遍，算四个指标并落库。
     * @param topK 每题取前几条片段，服务端夹到 [1, 5]
     * @return 本次运行的指标与逐题结果
     * @param topK 返回条数（最终结果条数上限，内部会夹取到合法区间）
     */
    public ApiResponse<?> run(@RequestParam(defaultValue = "5") int topK) {
        return ApiResponse.ok(evalService.run(SecurityUtils.getUserId(), topK));
    }

    @Operation(summary = "最近的评测批次")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    @GetMapping("/runs")
    /**
     * 查看最近的运行记录（不含逐题明细）。
     * @param limit 最多返回几条，服务端夹到 [1, 50]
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
     * @param runId 运行主键
     * @return 运行信息与逐题结果
     * @param runId 评测批次 ID（`kb_eval_run.id`）
     */
    public ApiResponse<?> detail(@PathVariable Long runId) {
        return ApiResponse.ok(evalService.detail(runId));
    }
}

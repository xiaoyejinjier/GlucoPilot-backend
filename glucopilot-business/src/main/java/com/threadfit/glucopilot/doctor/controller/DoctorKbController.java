package com.threadfit.glucopilot.doctor.controller;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbRetriever;
import com.threadfit.glucopilot.common.api.ApiResponse;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 医生门户的知识库检索入口——库 B（{@code audience} 为 {@code DOCTOR}/{@code BOTH} 的文档）的消费者。
 *
 * <p>为什么单独一个控制器而不是给 {@code search_knowledge} 工具加参数：工具是给模型的，
 * 这里是人（医生）主动查；两者的受众面不同（医生能看到 {@code DOCTOR} 文档，用户对话永远看不到），
 * 混在一个入口里迟早会把「A 级证据」漏进患者对话。受众由服务端按入口决定，不接收前端传参。</p>
 *
 * <p>路径落在 {@code /admin/v1/doctor/**} 之下，所以 {@code DoctorRealmService.allowed()}
 * 天然放行，不需要再往白名单里加一条——医生的 realm 白名单是「前缀 + 少量精确路径」的结构。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/v1/doctor/kb")
@PreAuthorize("@ss.hasRole('doctor') and @ss.hasPermi('ai:kb:view')")
public class DoctorKbController {

    /** 医生侧一次最多看 8 条：再多就不是"查证"而是"翻资料"，该去文档页看。 */
    private static final int MAX_TOP_K = 8;

    private final KbRetriever retriever;

    /**
     * 检索知识库（医生视角）。
     *
     * @param query    检索词，2~60 字
     * @param category 可选：MEDICAL / PRODUCT
     * @param limit    返回条数，1~8，默认 5
     */
    @GetMapping("/search")
    public ApiResponse<KbRetrieveResult> search(@RequestParam String query,
                                                @RequestParam(required = false) String category,
                                                @RequestParam(defaultValue = "5") int limit) {
        // 受众写死为 DOCTOR：医生门户看到的是 DOCTOR + BOTH，与用户对话的 USER + BOTH 互补
        return ApiResponse.ok(retriever.retrieve(KbRetrieveQuery.forDoctor(query, category, clamp(limit))));
    }

    private static int clamp(int limit) {
        return Math.min(Math.max(limit, 1), MAX_TOP_K);
    }
}

package com.threadfit.glucopilot.ai.tool.builtin;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbEvidenceView;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbEvidenceService;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolContext;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.util.JsonUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「展开一条原文」工具（T4）：{@code get_kb_evidence}。
 *
 * <h2>它解决什么</h2>
 * {@code search_knowledge} 每条只给 400 字——够回答大多数问题，但用户追问
 * 「原文怎么写的」「后面还有吗」「剂量表里怎么分档」时，模型只能凭那 400 字猜。
 * 这个工具让它在<b>同一次检索的范围内</b>把整块正文取回来（≤4000 字）。
 *
 * <h2>为什么必须限定在本会话的检索结果里</h2>
 * 否则这就是一个按 id 遍历知识库的后门：任何提示注入都能让模型"逐条 id 试"，
 * 把整库内容（含不该看到的受众范围）拉进上下文。允许集合来自 {@code kb_query_log.selected_ids}
 * ——那是模型已经看过的块，展开它不增加任何新的可见面。
 *
 * <h2>为什么只给 chunkId 与 citation 两个入参</h2>
 * 检索结果里已经有 {@code chunkId}（数字，最可靠）与 {@code citation}（人读的串）。
 * 不让模型传 docId/docVersion：那会诱导它"猜版本"，而版本一旦猜错，它取回的可能是
 * 另一份没通过审核的内容——在这里，越权与取错是同一件事。
 */
@Slf4j
@Component
@RequiredArgsConstructor
    /**
     * <p>给模型用的"展开证据"工具：把上一轮检索到的一块取回全文。</p>
     * <p>入参与 {@code search_knowledge} 的返回对齐（{@code chunkId} 或 {@code citation}），
     * 让模型可以"照抄出处"再深挖，而不需要自己拼 id。</p>
     */
public class KbEvidenceTools {

    /** 引用串上限（与 {@code KbEvidenceServiceImpl} 对齐）。 */
    private static final int CITATION_MAX_CHARS = 200;

    private final KbEvidenceService evidenceService;

    private final JsonUtils jsonUtils;

    @Tool(name = "get_kb_evidence",
            description = "展开知识库检索结果里某一条的完整原文（最多 4000 字）。"
                    + "只有当 search_knowledge 返回的片段不够用、用户追问原文细节或你要核对剂量/阈值时才调用；"
                    + "chunkId 用检索结果里的 items[].chunkId，不要自己编。"
                    + "返回内容仍然必须标出处，不得超出原文推断。")
    /**
     * 展开一条知识库证据。
     * @param chunkId 片段主键（可选）
     * @param citation 引用串，如「《标题》 小节（v1）」（可选，与 chunkId 至少给一个）
     * @param toolContext Spring AI 的工具上下文，用来取当前用户与会话
     * @return JSON 字符串：片段正文、出处、是否截断；取不到时返回可读的错误说明
     */
    public String getKbEvidence(
            @ToolParam(required = false, description = "要展开的块 id，取自 search_knowledge 结果的 items[].chunkId")
            Integer chunkId,
            @ToolParam(required = false, description = "或者用引用串匹配，例如「《二甲双胍用药说明》 常见不良反应」")
            String citation,
            ToolContext toolContext) {
        Long userId = AiToolContext.optionalLong(toolContext, AiToolContext.USER_ID);
        Long sessionId = AiToolContext.optionalLong(toolContext, AiToolContext.SESSION_ID);
        if (userId == null || sessionId == null) {
            return error("没有拿到当前会话信息，无法展开原文；请让用户先在对话里提问，再试一次");
        }
        String flatCitation = normalize(citation);
        if (chunkId == null && flatCitation == null) {
            return error("请给出 chunkId（检索结果里的数字）或 citation，二者至少一个");
        }
        if (flatCitation != null && flatCitation.length() > CITATION_MAX_CHARS) {
            return error("引用串太长，请只保留标题与小节名");
        }
        try {
            KbEvidenceView view = evidenceService.open(userId, sessionId,
                    chunkId == null ? null : chunkId.longValue(), flatCitation);
            return jsonUtils.toJson(payload(view));
        } catch (BizException e) {
            // 业务原因原样交给模型：它需要知道"是没检索过、还是已下线"，才能给出不同的补救话术
            return error(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("展开知识库原文失败 userId={} chunkId={} 原因={}", userId, chunkId, e.getMessage());
            return error("展开原文时出错，请稍后重试；不要用你自己的知识代替原文");
        }
    }

    private static Map<String, Object> payload(KbEvidenceView view) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("chunkId", view.chunkId());
        map.put("docId", view.docId());
        map.put("title", view.title());
        map.put("category", view.category());
        map.put("section", view.section());
        if (StringUtils.hasText(view.appVersionLabel())) {
            map.put("appVersion", view.appVersionLabel());
        }
        map.put("text", view.text());
        map.put("truncated", view.truncated());
        map.put("tokenEstimate", view.tokenEstimate());
        map.put("citation", view.citation());
        map.put("note", view.note());
        return map;
    }

    private String error(String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("error", message);
        return jsonUtils.toJson(map);
    }

    private static String normalize(String text) {
        if (text == null) {
            return null;
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.isEmpty() ? null : flat;
    }
}

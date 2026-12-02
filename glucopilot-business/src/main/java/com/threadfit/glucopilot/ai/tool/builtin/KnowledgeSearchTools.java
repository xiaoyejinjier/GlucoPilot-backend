package com.threadfit.glucopilot.ai.tool.builtin;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbRetriever;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolContext;
import com.threadfit.glucopilot.common.util.JsonUtils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 知识库检索工具（{@code search_knowledge}）。
 *
 * <p>用途是「官方资料里怎么说的」——用药说明、指标解释、产品手册这类内容由人审过、有版本，
 * 比模型的参数知识可信。工具只把原文片段交回去，<b>不生成结论</b>：答案怎么组织由对话模型决定，
 * 但必须标出处。
 *
 * <p>三条刻意的限制：
 * <ul>
 *   <li><b>条数封顶 5 条、单条 ≤400 字</b>：再多会把当前话题挤出上下文；</li>
 *   <li><b>只返回已发布且在有效期内的块</b>：过滤在检索层做（回源校验），工具这层不再判断；</li>
 *   <li><b>空结果要明说没收录</b>：这一行的 {@code hint} 会把话术直接给模型，
 *       避免它把"没查到"说成"我知道但没写"。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeSearchTools {

    private static final int DEFAULT_LIMIT = 3;

    private static final int MAX_LIMIT = 5;

    private static final int QUERY_MIN_CHARS = 2;

    private static final int QUERY_MAX_CHARS = 60;

    private final KbRetriever kbRetriever;

    private final JsonUtils jsonUtils;

    @Tool(
            name = "search_knowledge",
            description =
                    "检索官方知识库（用药说明、指标解释、注意事项、产品使用说明），返回原文片段与出处。"
                            + "用户问到具体药物剂量与禁忌、指标含义、检查结果解释、App 功能怎么用时使用；"
                            + "回答必须基于返回的原文，并说明出自哪篇文档；"
                            + "返回为空说明知识库没有收录，要如实说不知道，不要用你自己的知识补一段。")
    public String searchKnowledge(
            @ToolParam(description = "要查的问题或关键词，2~60 个字，例如「二甲双胍常见不良反应」「餐后血糖目标」")
                    String query,
            @ToolParam(required = false, description = "只查某一类：MEDICAL 医学知识 / PRODUCT 产品手册，不填为不限")
                    String category,
            @ToolParam(required = false, description = "返回条数，1~5，默认 3")
                    Integer limit,
            ToolContext toolContext) {

        Long userId = AiToolContext.optionalLong(toolContext, AiToolContext.USER_ID);
        String keyword = normalize(query);
        if (keyword == null) {
            return error("检索词不能为空，请给出要查的问题或关键词");
        }
        if (keyword.length() < QUERY_MIN_CHARS) {
            return error("检索词太短，请给出至少 " + QUERY_MIN_CHARS + " 个字，例如「二甲双胍禁忌」");
        }
        if (keyword.length() > QUERY_MAX_CHARS) {
            return error("检索词太长，请控制在 " + QUERY_MAX_CHARS + " 个字以内");
        }
        String normalizedCategory = normalizeCategory(category);
        if (normalizedCategory == null && category != null && !category.isBlank()) {
            return error("类别只能是 MEDICAL 或 PRODUCT，不填表示不限");
        }
        int size = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(limit, MAX_LIMIT));

        KbRetrieveResult result;
        try {
            result = kbRetriever.retrieve(KbRetrieveQuery.of(keyword, normalizedCategory, size));
        } catch (RuntimeException e) {
            log.error("工具 search_knowledge 检索失败 userId={} query={}", userId, keyword, e);
            return error("检索知识库时出错，请稍后重试；不要用你自己的知识代替检索结果");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("query", keyword);
        payload.put("category", normalizedCategory);
        payload.put("hitCount", result.passages().size());
        payload.put("degraded", result.degraded());
        payload.put("items", items(result.passages()));
        payload.put("hint", result.note());
        log.info("工具 search_knowledge 执行 userId={} query={} category={} 命中 {} 降级 {}",
                userId, keyword, normalizedCategory, result.passages().size(), result.degraded());
        return jsonUtils.toJson(payload);
    }

    private static List<Map<String, Object>> items(List<KbPassage> passages) {
        List<Map<String, Object>> list = new ArrayList<>(passages.size());
        for (KbPassage passage : passages) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("docId", passage.docId());
            map.put("docVersion", passage.docVersion());
            map.put("chunkId", passage.chunkId());
            map.put("title", passage.title());
            map.put("category", passage.category());
            map.put("section", passage.headingPath());
            map.put("text", passage.text());
            map.put("truncated", passage.truncated());
            list.add(map);
        }
        return list;
    }

    private static String normalize(String text) {
        if (text == null) {
            return null;
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.isEmpty() ? null : flat;
    }

    private static String normalizeCategory(String category) {
        String raw = normalize(category);
        if (raw == null) {
            return null;
        }
        String upper = raw.toUpperCase(Locale.ROOT);
        return "MEDICAL".equals(upper) || "PRODUCT".equals(upper) ? upper : null;
    }

    private String error(String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("error", message);
        return jsonUtils.toJson(map);
    }
}

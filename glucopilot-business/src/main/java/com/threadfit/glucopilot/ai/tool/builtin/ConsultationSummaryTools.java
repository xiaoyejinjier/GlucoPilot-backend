package com.threadfit.glucopilot.ai.tool.builtin;

import com.threadfit.glucopilot.ai.tool.port.ConsultationSummaryQuery;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolContext;
import com.threadfit.glucopilot.common.util.JsonUtils;

import lombok.extern.slf4j.Slf4j;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「查问诊结果摘要」工具（批6）：{@code get_consultation_summaries}。
 *
 * <h2>它解决什么</h2>
 * 用户在对话里问「我上次问诊医生怎么说的」「我之前咨询过血糖偏高，结论是什么」时，
 * 模型若不查，就只能靠对话历史里的只言片语，容易张冠李戴。这个工具让它把用户<b>本人</b>
 * 的、已生成的问诊摘要按时间倒序取回来。
 *
 * <h2>为什么只有本人、只读、无游标</h2>
 * <ul>
 *   <li>归属靠 {@link ConsultationSummaryQuery#list} 的 JOIN 校验（只回本人），模型拿不到
 *       别人的摘要——这是和知识库证据工具同一类的「越权即取错」防线；</li>
 *   <li>只读、返回体积有上限（条数封顶、单条正文截断），不暴露任何写路径；</li>
 *   <li>不给分页游标：给了就会翻页找摘要，几轮下来吃光工具调用上限。</li>
 * </ul>
 */
@Slf4j
@Component
public class ConsultationSummaryTools {

    /** 单条摘要正文最多给模型这么多字，防止把整份报告塞进上下文。 */
    private static final int SUMMARY_MAX_CHARS = 300;

    /** 单条主诉最多给这么多字。 */
    private static final int COMPLAINT_MAX_CHARS = 100;

    private final ConsultationSummaryQuery query;

    private final JsonUtils jsonUtils;

    public ConsultationSummaryTools(ConsultationSummaryQuery query, JsonUtils jsonUtils) {
        this.query = query;
        this.jsonUtils = jsonUtils;
    }

    /**
     * 查当前用户本人最近生成的问诊结果摘要。
     *
     * @param limit       最多返回几条（1~10，默认 5）
     * @param toolContext Spring AI 工具上下文，用来取当前用户
     * @return JSON：total 与 items（consultationId / topic / chiefComplaint / summaryText / generatedAt）；
     *         取不到时返回可读错误说明
     */
    @Tool(name = "get_consultation_summaries",
            description = "查当前用户本人最近几次问诊的 AI 结果摘要（主诉、结论正文、生成时间）。"
                    + "只有当用户问起「我上次/之前问诊/咨询医生时结论是什么」这类需要回顾问诊记录的问题时才调用；"
                    + "返回的只是摘要，不包含医生报告的完整原文，不要凭它推断剂量或检查结果。"
                    + "limit 控制条数（1~10，默认 5），不需要传时间。")
    public String getConsultationSummaries(
            @ToolParam(required = false, description = "最多返回几条，1~10，默认 5")
            Integer limit,
            ToolContext toolContext) {
        Long userId = AiToolContext.optionalLong(toolContext, AiToolContext.USER_ID);
        if (userId == null) {
            return error("没有拿到当前用户信息，无法查询问诊摘要；请让用户先在对话里提问，再试一次");
        }
        int n = limit == null ? 5 : Math.min(Math.max(limit, 1), 10);
        try {
            List<ConsultationSummaryQuery.Item> items = query.list(userId, n);
            return jsonUtils.toJson(payload(items));
        } catch (RuntimeException e) {
            log.warn("查询问诊摘要失败 userId={} 原因={}", userId, e.getMessage());
            return error("查询问诊摘要时出错，请稍后重试；不要凭自己的印象编造用户的问诊结论");
        }
    }

    private Map<String, Object> payload(List<ConsultationSummaryQuery.Item> items) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("total", items.size());
        List<Map<String, Object>> list = new ArrayList<>(items.size());
        for (ConsultationSummaryQuery.Item item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("consultationId", item.consultationId());
            row.put("topic", item.topic());
            row.put("chiefComplaint", truncate(item.chiefComplaint(), COMPLAINT_MAX_CHARS));
            row.put("summaryText", truncate(item.summaryText(), SUMMARY_MAX_CHARS));
            row.put("generatedAt", item.generatedAt());
            list.add(row);
        }
        map.put("items", list);
        return map;
    }

    private String error(String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("error", message);
        return jsonUtils.toJson(map);
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars) + "…";
    }
}

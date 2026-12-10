package com.threadfit.glucopilot.ai.business.consultsum.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryResult;

/**
 * 把模型的 JSON 输出解析成 {@link ConsultSummaryResult}。
 *
 * <h2>解析为什么是「宽容 + 收口」</h2>
 * 模型可能带 Markdown 围栏、可能多写一段解释、字段值可能超长。这里做的三件事：
 * <ul>
 *   <li><b>宽容</b>：剥掉代码围栏、只取第一个 '{' 到最后一个 '}' 之间的内容；
 *       数组字段缺失时按 '[]' 处理、字符串字段缺失时按空串处理；</li>
 *   <li><b>收口</b>：主诉与正文两者都必须非空，否则视为这次输出不可用（抛可重试异常）；</li>
 *   <li><b>截断</b>：每个字符串字段截到提示词约定上限，防止模型啰嗦撑爆列宽。</li>
 * </ul>
 *
 * <p>所有解析失败都抛 {@link ConsultSummaryException}(permanent=false)：这不是「报告为空」
 * 那种永久失败，而是「这次模型没给对」，重试一次很可能就正常了。</p>
 */
public final class ConsultSummaryParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final int MAX_CHIEF = 80;
    private static final int MAX_ASSESSMENT = 200;
    private static final int MAX_FOLLOW_UP = 150;
    private static final int MAX_SUMMARY = 300;

    private ConsultSummaryParser() {
    }

    /**
     * 解析模型的原始输出。
     *
     * @param raw 模型返回的原始文本，可能是纯 JSON，也可能带围栏/前后缀
     * @return 规范化后的摘要字段
     * @throws ConsultSummaryException 输出为空、不是 JSON、或缺少主诉/正文
     */
    public static ConsultSummaryResult parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ConsultSummaryException("模型未返回内容", false);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(stripFences(raw));
        } catch (JsonProcessingException ex) {
            throw new ConsultSummaryException("模型输出不是合法 JSON", false);
        }
        if (root == null || !root.isObject()) {
            throw new ConsultSummaryException("模型输出不是 JSON 对象", false);
        }
        String chief = truncate(text(root, "chiefComplaint"), MAX_CHIEF);
        String summary = truncate(text(root, "summaryText"), MAX_SUMMARY);
        if (chief.isBlank() || summary.isBlank()) {
            throw new ConsultSummaryException("模型输出缺少主诉或正文", false);
        }
        return new ConsultSummaryResult(
                chief,
                truncate(text(root, "assessmentDigest"), MAX_ASSESSMENT),
                array(root, "medicationActions"),
                array(root, "lifestyleActions"),
                truncate(text(root, "followUp"), MAX_FOLLOW_UP),
                array(root, "redFlags"),
                summary);
    }

    /** 取一个字符串字段；缺失或类型不对时返回空串。 */
    private static String text(JsonNode root, String field) {
        JsonNode node = root.path(field);
        return node.isTextual() ? node.asText() : "";
    }

    /** 取一个数组字段并序列化成紧凑 JSON；缺失或类型不对时返回 '[]'。 */
    private static String array(JsonNode root, String field) {
        JsonNode node = root.path(field);
        if (!node.isArray()) {
            return "[]";
        }
        try {
            return MAPPER.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            return "[]";
        }
    }

    /** 剥掉 ```json / ``` 围栏，只留第一个 '{' 到最后一个 '}' 之间的内容。 */
    private static String stripFences(String raw) {
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return raw.trim();
        }
        return raw.substring(start, end + 1);
    }

    /** 按上限截断（中文按字符数）；上限 <= 0 表示不截。 */
    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        if (max <= 0 || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}

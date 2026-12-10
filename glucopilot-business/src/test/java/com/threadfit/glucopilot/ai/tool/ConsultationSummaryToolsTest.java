package com.threadfit.glucopilot.ai.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.threadfit.glucopilot.ai.tool.builtin.ConsultationSummaryTools;
import com.threadfit.glucopilot.ai.tool.port.ConsultationSummaryQuery;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolContext;
import com.threadfit.glucopilot.common.util.JsonUtils;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * 问诊摘要查询工具的契约。它和知识库/记忆工具同类：只读、只回当前用户本人、返回体积有上限，
 * 缺当前用户或查询失败都要给可读错误而不是抛异常（抛了会把整轮对话打断）。
 */
class ConsultationSummaryToolsTest {

    private static final ToolContext CONTEXT =
            new ToolContext(Map.of(AiToolContext.USER_ID, 7L, AiToolContext.SESSION_ID, 19L));

    private final ObjectMapper mapper = new ObjectMapper();

    private static ConsultationSummaryTools tools(ConsultationSummaryQuery query) {
        return new ConsultationSummaryTools(query, new JsonUtils(new ObjectMapper()));
    }

    private static JsonNode parse(ObjectMapper mapper, String json) {
        return mapper.readTree(json);
    }

    @Test
    void 命中时返回条数与字段() {
        ConsultationSummaryQuery query = mock(ConsultationSummaryQuery.class);
        when(query.list(7L, 5)).thenReturn(List.of(
                new ConsultationSummaryQuery.Item(100L, "血糖管理", "餐后血糖高",
                        "控制饮食，两周后复测。", "2026-12-10T10:00")));

        JsonNode root = parse(mapper, tools(query).getConsultationSummaries(5, CONTEXT));

        assertThat(root.get("total").asInt()).isEqualTo(1);
        JsonNode item = root.get("items").get(0);
        assertThat(item.get("consultationId").asLong()).isEqualTo(100L);
        assertThat(item.get("topic").asString()).isEqualTo("血糖管理");
        assertThat(item.get("chiefComplaint").asString()).isEqualTo("餐后血糖高");
        assertThat(item.get("summaryText").asString()).isEqualTo("控制饮食，两周后复测。");
        assertThat(item.get("generatedAt").asString()).isEqualTo("2026-12-10T10:00");
    }

    @Test
    void limit越界被夹到一至十() {
        ConsultationSummaryQuery query = mock(ConsultationSummaryQuery.class);
        when(query.list(7L, 10)).thenReturn(List.of());

        tools(query).getConsultationSummaries(99, CONTEXT);

        verify(query).list(eq(7L), eq(10));
    }

    @Test
    void limit缺省按五() {
        ConsultationSummaryQuery query = mock(ConsultationSummaryQuery.class);
        when(query.list(7L, 5)).thenReturn(List.of());

        tools(query).getConsultationSummaries(null, CONTEXT);

        verify(query).list(eq(7L), eq(5));
    }

    @Test
    void 缺当前用户返回可读错误而不是抛异常() {
        ConsultationSummaryQuery query = mock(ConsultationSummaryQuery.class);

        String out = tools(query).getConsultationSummaries(5, new ToolContext(Map.of()));

        assertThat(out).contains("\"error\"");
        assertThat(out).contains("没有拿到当前用户信息");
        verify(query, org.mockito.Mockito.never()).list(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void 单条正文超过上限时截断并加省略号() {
        ConsultationSummaryQuery query = mock(ConsultationSummaryQuery.class);
        String longText = "很".repeat(320);
        when(query.list(7L, 5)).thenReturn(List.of(
                new ConsultationSummaryQuery.Item(100L, "血糖", "主诉", longText, "2026-12-10T10:00")));

        JsonNode item = parse(mapper, tools(query).getConsultationSummaries(5, CONTEXT))
                .get("items").get(0);

        String text = item.get("summaryText").asString();
        assertThat(text).hasSize(301); // 300 字 + 省略号
        assertThat(text).endsWith("…");
    }

    @Test
    void 查询抛异常返回可读错误而不是抛给模型() {
        ConsultationSummaryQuery query = mock(ConsultationSummaryQuery.class);
        when(query.list(7L, 5)).thenThrow(new IllegalStateException("数据库不可用"));

        String out = tools(query).getConsultationSummaries(5, CONTEXT);

        assertThat(out).contains("\"error\"");
        assertThat(out).contains("请稍后重试");
        assertThat(out).contains("不要凭自己的印象编造");
    }
}

package com.threadfit.glucopilot.ai.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbRetriever;
import com.threadfit.glucopilot.ai.tool.builtin.KnowledgeSearchTools;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolContext;
import com.threadfit.glucopilot.common.util.JsonUtils;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * 知识库检索工具的契约。
 *
 * <p>它和别的只读工具不同：返回的是「原文 + 出处」，模型会照着念。所以这里重点守三件事——
 * <b>空结果必须带"没收录"的话术</b>（否则模型会用自己的知识补一段）、
 * <b>出处字段不能丢</b>（丢了模型没法标引用）、<b>参数越界给可读错误而不是抛异常</b>。
 */
class KnowledgeSearchToolsTest {

    private static final ToolContext CONTEXT =
            new ToolContext(Map.of(AiToolContext.USER_ID, 7L, AiToolContext.SESSION_ID, 19L));

    private final ObjectMapper mapper = new ObjectMapper();

    private static JsonUtils json() {
        return new JsonUtils(new ObjectMapper());
    }

    private static JsonNode parse(ObjectMapper mapper, String json) {
        return mapper.readTree(json);
    }

    @Test
    void 命中时返回原文与出处() {
        KbRetriever retriever = mock(KbRetriever.class);
        when(retriever.retrieve(any())).thenReturn(new KbRetrieveResult(
                List.of(new KbPassage(6L, 1, 11L, "二甲双胍用药说明", "MEDICAL",
                        "二甲双胍用药说明 > 常见不良反应", "胃肠道反应最常见。", 0.032, false)),
                2, 1, false, "以下内容来自知识库原文"));

        String out = new KnowledgeSearchTools(retriever, json())
                .searchKnowledge("二甲双胍常见不良反应", null, 3, CONTEXT);

        JsonNode root = parse(mapper, out);
        assertThat(root.get("hitCount").asInt()).isEqualTo(1);
        assertThat(root.get("degraded").asBoolean()).isFalse();
        JsonNode item = root.get("items").get(0);
        assertThat(item.get("title").asString()).isEqualTo("二甲双胍用药说明");
        assertThat(item.get("section").asString()).isEqualTo("二甲双胍用药说明 > 常见不良反应");
        assertThat(item.get("chunkId").asLong()).isEqualTo(11L);
        assertThat(item.get("text").asString()).contains("胃肠道");
        assertThat(root.get("hint").asString()).contains("知识库原文");
    }

    @Test
    void 空结果要把没收录的话术交给模型() {
        KbRetriever retriever = mock(KbRetriever.class);
        when(retriever.retrieve(any())).thenReturn(KbRetrieveResult.empty(
                "知识库里没有检索到相关资料；请如实告诉用户「知识库暂时没有收录这个问题」，不要凭印象编造。"));

        String out = new KnowledgeSearchTools(retriever, json())
                .searchKnowledge("某个没收录的主题", null, 3, CONTEXT);

        JsonNode root = parse(mapper, out);
        assertThat(root.get("hitCount").asInt()).isZero();
        assertThat(root.get("hint").asString()).contains("没有收录");
    }

    @Test
    void 检索词过短给出可读错误且不打库() {
        KbRetriever retriever = mock(KbRetriever.class);

        String out = new KnowledgeSearchTools(retriever, json()).searchKnowledge("甲", null, 3, CONTEXT);

        assertThat(parse(mapper, out).get("error").asString()).contains("太短");
        verify(retriever, never()).retrieve(any());
    }

    @Test
    void 非法的类别要报错而不是悄悄忽略() {
        KbRetriever retriever = mock(KbRetriever.class);

        String out = new KnowledgeSearchTools(retriever, json())
                .searchKnowledge("二甲双胍", "medicine", 3, CONTEXT);

        assertThat(parse(mapper, out).get("error").asString()).contains("MEDICAL");
        verify(retriever, never()).retrieve(any());
    }

    @Test
    void 条数越界被夹到上限并规范化类别() {
        KbRetriever retriever = mock(KbRetriever.class);
        when(retriever.retrieve(any())).thenReturn(KbRetrieveResult.empty("没有"));

        new KnowledgeSearchTools(retriever, json()).searchKnowledge("二甲双胍", "medical", 99, CONTEXT);

        verify(retriever).retrieve(argThat(query -> query.topK() == 5 && "MEDICAL".equals(query.category())));
    }

    @Test
    void 检索层抛异常时返回错误提示而不要把异常抛给模型() {
        KbRetriever retriever = mock(KbRetriever.class);
        when(retriever.retrieve(any())).thenThrow(new IllegalStateException("数据库不可用"));

        String out = new KnowledgeSearchTools(retriever, json())
                .searchKnowledge("二甲双胍", null, 3, CONTEXT);

        assertThat(parse(mapper, out).get("error").asString()).contains("稍后重试");
    }
}

package com.threadfit.glucopilot.ai.tool;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbEvidenceView;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbEvidenceService;
import com.threadfit.glucopilot.ai.tool.builtin.KbEvidenceTools;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolContext;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.util.JsonUtils;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code get_kb_evidence} 这一层的职责：参数校验、把失败翻成模型能读的错误、成功时给出可引用的字段。
 *
 * <p>允许集合与可见性校验在 {@code KbEvidenceServiceImpl} 里测；这里只测"工具边界"。
 */
class KbEvidenceToolsTest {

    private final JsonUtils jsonUtils = new JsonUtils(new JsonMapper());

    private static ToolContext context() {
        return new ToolContext(Map.of(
                AiToolContext.USER_ID, 7L,
                AiToolContext.SESSION_ID, 19L));
    }

    private static KbEvidenceView view() {
        return new KbEvidenceView(501L, 8L, "二甲双胍用药说明", "MEDICAL", "用法与剂量", "v3",
                "起始 500mg，每日 1 次。", false, 12,
                "《二甲双胍用药说明》 用法与剂量（v3）", KbEvidenceView.NOTE);
    }

    @Test
    void 成功时把出处与正文一起给出() {
        KbEvidenceService service = mock(KbEvidenceService.class);
        when(service.open(eq(7L), eq(19L), eq(501L), isNull())).thenReturn(view());
        KbEvidenceTools tools = new KbEvidenceTools(service, jsonUtils);

        String json = tools.getKbEvidence(501, null, context());

        assertThat(json).contains("\"chunkId\":501");
        assertThat(json).contains("二甲双胍用药说明");
        assertThat(json).contains("《二甲双胍用药说明》 用法与剂量（v3）");
        assertThat(json).contains("\"appVersion\":\"v3\"");
        assertThat(json).contains("标出处");
    }

    @Test
    void 两者都没给时直接报错且不打服务() {
        KbEvidenceService service = mock(KbEvidenceService.class);
        KbEvidenceTools tools = new KbEvidenceTools(service, jsonUtils);

        String json = tools.getKbEvidence(null, "   ", context());

        assertThat(json).contains("error");
        assertThat(json).contains("至少一个");
        verify(service, never()).open(any(), any(), any(), any());
    }

    @Test
    void 缺少会话信息时给出可行动的错误() {
        KbEvidenceService service = mock(KbEvidenceService.class);
        KbEvidenceTools tools = new KbEvidenceTools(service, jsonUtils);

        String json = tools.getKbEvidence(501, null, new ToolContext(Map.of()));

        assertThat(json).contains("没有拿到当前会话信息");
        verify(service, never()).open(any(), any(), any(), any());
    }

    @Test
    void 业务异常原因原样交给模型() {
        KbEvidenceService service = mock(KbEvidenceService.class);
        when(service.open(any(), any(), any(), any()))
                .thenThrow(new BizException(com.threadfit.glucopilot.common.api.ErrorCode.BAD_REQUEST,
                        "这条引用已经下线或未发布，不能再展开；请重新检索一次"));
        KbEvidenceTools tools = new KbEvidenceTools(service, jsonUtils);

        String json = tools.getKbEvidence(501, null, context());

        // 模型要能区分"没检索过""已下线""id 不在集合内"，才给得出不同的补救话术
        assertThat(json).contains("已经下线或未发布");
    }

    @Test
    void 引用串超长时拒绝() {
        KbEvidenceService service = mock(KbEvidenceService.class);
        KbEvidenceTools tools = new KbEvidenceTools(service, jsonUtils);

        String json = tools.getKbEvidence(null, "甲".repeat(300), context());

        assertThat(json).contains("引用串太长");
        verify(service, never()).open(any(), any(), any(), any());
    }
}

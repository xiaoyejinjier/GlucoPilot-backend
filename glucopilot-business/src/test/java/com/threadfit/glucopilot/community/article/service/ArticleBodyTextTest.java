package com.threadfit.glucopilot.community.article.service;

import static org.junit.jupiter.api.Assertions.*;

import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.community.article.support.ArticleBodyText;
import com.threadfit.glucopilot.community.moderation.service.CommunityModerationJudge;
import com.threadfit.glucopilot.community.moderation.service.CommunityModerationQueue;

import org.junit.jupiter.api.Test;

import java.util.List;

class ArticleBodyTextTest {
    private static String formatted(String html) {
        return "<div data-gp-format=\"bold-v1\">" + html + "</div>";
    }

    @Test
    void plainTextAndExistingLiteralMarkupRemainUnchanged() {
        assertEquals("", ArticleBodyText.text(null));
        assertEquals("原文\n第二行", ArticleBodyText.text("原文\n第二行"));
        assertEquals("<p>历史原文</p>", ArticleBodyText.text("<p>历史原文</p>"));
    }

    @Test
    void boldTextParagraphsAndEntitiesProduceVisibleTextWithoutDoubleDecoding() {
        assertEquals(
                "前<strong>原文 &lt;\n后",
                ArticleBodyText.text(
                        formatted("<p>前<strong>&lt;strong&gt;</strong>原文 &amp;lt;</p><p>后</p>")));
        assertEquals("a\n\nb", ArticleBodyText.text(formatted("<p>a</p><p></p><p>b</p>")));
    }

    @Test
    void unsafeAndMalformedDeclaredFormatsAreRejected() {
        for (String html :
                List.of(
                        "<p><img src=\"x\"></p>",
                        "<p><strong onclick=\"x\">字</strong></p>",
                        "<p><script>x</script></p>",
                        "<p><strong>缺结束</p>",
                        "<p>字</p><a href=\"x\">链接</a>",
                        "<p>&#x41;</p>",
                        "<p>未转义&符号</p>")) {
            assertThrows(BizException.class, () -> ArticleBodyText.text(formatted(html)));
        }
    }

    @Test
    void summaryAndModerationUseVisibleTextEvenWhenAWordIsSplitByFormatting() {
        String body = formatted("<p>请<strong>微</strong>信联系</p><p>下一行</p>");
        assertEquals("请微信联系 下一行", CommunityPublicationService.summary(body));
        var request =
                CommunityModerationJudge.request(
                        new CommunityModerationQueue.Job(1, 1, "标题", body, List.of("标签")));
        assertTrue(request.toString().contains("请微信联系"));
        assertFalse(request.toString().contains("<strong>"));
    }
}

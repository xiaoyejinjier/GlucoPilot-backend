package com.threadfit.glucopilot.community.article.support;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;

import java.util.regex.Pattern;

/** 读取文章编辑器的受控加粗正文，供长度校验和纯文本摘要使用；旧纯文本保持兼容。 */
public final class ArticleBodyText {
    private static final String OPEN = "<div data-gp-format=\"bold-v1\">";
    private static final String CLOSE = "</div>";
    private static final Pattern FORMAT =
            Pattern.compile(
                    "\\A<div"
                        + " data-gp-format=\"bold-v1\">(?:<p>[^<]*+(?:<strong>[^<]*+</strong>[^<]*+)*</p>)+</div>\\z");
    private static final Pattern INVALID_ENTITY = Pattern.compile("&(?!(?:amp|lt|gt|quot|#39);)");

    private ArticleBodyText() {}

    /** 校验已声明的加粗格式并取可见文字；拒绝附加属性、外链、图片及未转义HTML。 */
    public static String text(String body) {
        if (body == null) {
            return "";
        }
        if (!body.startsWith(OPEN)) {
            return body;
        }
        if (!FORMAT.matcher(body).matches() || INVALID_ENTITY.matcher(body).find()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "文章正文格式不合法");
        }
        String text =
                body.substring(OPEN.length(), body.length() - CLOSE.length())
                        .replace("</p><p>", "\n")
                        .replace("<p>", "")
                        .replace("</p>", "")
                        .replace("<strong>", "")
                        .replace("</strong>", "");
        // 最后解码amp，避免把用户原文中的实体字样二次解释。
        return text.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&amp;", "&");
    }
}

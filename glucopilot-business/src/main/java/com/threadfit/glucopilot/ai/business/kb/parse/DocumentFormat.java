package com.threadfit.glucopilot.ai.business.kb.parse;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 知识库文档支持的格式。
 *
 * <h2>为什么是枚举而不是字符串</h2>
 * 解析器注册表以它为键（{@link java.util.EnumMap}），格式判定、magic 校验、错误码都围着它转；
 * 用字符串的话拼错一个字母就变成"找不到解析器"，而排查要跨三个类。
 *
 * <h2>为什么 {@code .doc} / HTML 不在里面</h2>
 * 产品决策（解析设计 P1）：只支持 pdf / docx / md / txt。
 * {@code .doc}（OLE2 容器）与 HTML 都明确回 {@code UNSUPPORTED_FORMAT} 并附上"请另存为 docx/pdf"的提示——
 * 不做的原因是它们要么需要 LibreOffice 之类的重依赖，要么解析出来的结构远不如 docx 完整。
 */
public enum DocumentFormat {

    PDF(List.of("pdf"), List.of("application/pdf")),

    DOCX(List.of("docx"),
            List.of("application/vnd.openxmlformats-officedocument.wordprocessingml.document")),

    MARKDOWN(List.of("md", "markdown"), List.of("text/markdown")),

    TXT(List.of("txt"), List.of("text/plain"));

    private final List<String> extensions;
    private final List<String> mediaTypes;

    DocumentFormat(List<String> extensions, List<String> mediaTypes) {
        this.extensions = List.copyOf(extensions);
        this.mediaTypes = List.copyOf(mediaTypes);
    }

    /** 允许的扩展名（小写、不含点）。 */
    public List<String> extensions() {
        return extensions;
    }

    /** 允许的 media type（小写）。 */
    public List<String> mediaTypes() {
        return mediaTypes;
    }

    /**
     * 按扩展名查格式；空值或未知返回 {@link Optional#empty()}。
     * @param extension 扩展名（小写、不含点）
     */
    public static Optional<DocumentFormat> byExtension(String extension) {
        if (extension == null || extension.isBlank()) {
            return Optional.empty();
        }
        String normalized = extension.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        for (DocumentFormat format : values()) {
            if (format.extensions.contains(normalized)) {
                return Optional.of(format);
            }
        }
        return Optional.empty();
    }

    /**
     * 按 media type 查格式（忽略 {@code ;charset=...} 之类参数）。
     * @param mediaType MIME 类型（`text/markdown` 等，仅用于日志与兜底判定）
     */
    public static Optional<DocumentFormat> byMediaType(String mediaType) {
        if (mediaType == null || mediaType.isBlank()) {
            return Optional.empty();
        }
        String normalized = mediaType.trim().toLowerCase(Locale.ROOT);
        int semicolon = normalized.indexOf(';');
        if (semicolon >= 0) {
            normalized = normalized.substring(0, semicolon).trim();
        }
        for (DocumentFormat format : values()) {
            if (format.mediaTypes.contains(normalized)) {
                return Optional.of(format);
            }
        }
        return Optional.empty();
    }

    /** 所有扩展名（用于拼提示语与前端 accept）。 */
    public static List<String> allExtensions() {
        return Arrays.stream(values()).flatMap(f -> f.extensions.stream()).toList();
    }
}

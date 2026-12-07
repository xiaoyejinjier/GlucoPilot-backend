package com.threadfit.glucopilot.ai.business.kb.parse;

import java.text.Normalizer;

/**
 * 文本规范化：解析与切片唯一的"改写正文"入口。
 *
 * <h2>为什么必须有版本号</h2>
 * 规范化会改变文本，而 chunk 的 {@code content_hash} 由规范化后的正文算出。
 * 如果哪天调整规则（比如开始折叠全角空格），同一个文档会算出不同的 hash，
 * 所有 chunk 都被判成"新的"、全部重算 embedding。带上 {@link #VERSION} 并在 hash 里引用它，
 * 下次改规则时只需提升版本号，就能让"这次变化是有意的"在数据里留下痕迹。
 *
 * <h2>为什么不做的事更多</h2>
 * 不转半角标点、不做繁简转换、不删标点——这些都会改变语义。
 * 规范化只处理<b>显示层噪声</b>：编码残留、不可见字符、不统一的换行与空白。
 */
public final class TextNormalizer {

    /** 规范化规则版本；改规则必须提升它（见类注释）。 */
    public static final String VERSION = "v1";

    private TextNormalizer() {
    }

    /**
     * 整篇规范化：统一换行、去掉不可见字符、折叠行内空白与多余空行。
     *
     * @param text 原始文本，可为 {@code null}
     * @return 规范化后的文本（永不为 {@code null}）
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String s = Normalizer.normalize(text, Normalizer.Form.NFC);
        s = stripInvisible(s);
        s = s.replace("\r\n", "\n").replace('\r', '\n');

        String[] lines = s.split("\n", -1);
        StringBuilder sb = new StringBuilder(s.length());
        int blankRun = 0;
        for (String raw : lines) {
            String line = collapseSpaces(raw);
            if (line.isEmpty()) {
                blankRun++;
                // 连续空行折叠成一个空行：视觉上保留分段，但不再给 token 付费
                if (blankRun == 1 && sb.length() > 0) {
                    sb.append('\n');
                }
                continue;
            }
            blankRun = 0;
            sb.append(line).append('\n');
        }
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString().strip();
    }

    /**
     * 单行规范化：折叠行内空白（段落拼接时用）。
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static String normalizeLine(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return collapseSpaces(stripInvisible(Normalizer.normalize(text, Normalizer.Form.NFC))).strip();
    }

    /** 去掉零宽字符、BOM、软连字符。 */
    private static String stripInvisible(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\uFEFF' || c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\u00AD') {
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** 把制表符、连续半角空格、全角空格统一成单个半角空格。 */
    private static String collapseSpaces(String line) {
        StringBuilder sb = new StringBuilder(line.length());
        boolean lastSpace = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            boolean space = c == ' ' || c == '\t' || c == '\u00A0' || c == '\u3000';
            if (space) {
                if (!lastSpace && sb.length() > 0) {
                    sb.append(' ');
                }
                lastSpace = true;
                continue;
            }
            lastSpace = false;
            sb.append(c);
        }
        return sb.toString().strip();
    }

    /**
     * 字符数口径：按 Unicode 码点计，与 {@code String.length()} 对 emoji 会不一致。
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static int charCount(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return text.codePointCount(0, text.length());
    }
}

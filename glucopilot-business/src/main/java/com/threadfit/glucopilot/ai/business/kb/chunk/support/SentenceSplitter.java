package com.threadfit.glucopilot.ai.business.kb.chunk.support;

import java.util.ArrayList;
import java.util.List;

/**
 * 句子切分与断点回退。
 *
 * <h2>为什么要专门处理小数点与单位</h2>
 * 医疗文本里「空腹血糖 7.0mmol/L」「每日 2.5mg」这类串极多。若按 {@code .} 一刀切，
 * 「7」与「0mmol」会被切开，切出来的块既读不通，也会让「7.0」这个关键数值在两侧都缺失。
 * 因此 {@code .} 只有在"后面跟空白且前一个字符不是数字"时才算句末。
 *
 * <h2>为什么断点是"优先级 + 距离窗口"而不是"只看优先级"</h2>
 * 只看优先级（段落 > 句号 > 分号 > 逗号）会得到一个很短的块：
 * 目标 380 token 的地方没有段落边界，它可能一路回退到上一个段尾，块只剩 80 token。
 * 正确做法是先在目标附近（±25%）找最高优先级断点，找不到再放宽窗口。
 */
public final class SentenceSplitter {

    /** 句末标点（强断点）。 */
    private static final String STRONG = "。！？；!?;";

    /** 次级断点（长句内部）。 */
    private static final String WEAK = "，、,：:";

    private SentenceSplitter() {
    }

    /**
     * 切成句子：在强断点处断，保留标点；空白折叠。
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static List<String> split(String text) {
        List<String> sentences = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return sentences;
        }
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            current.append(c);
            if (STRONG.indexOf(c) >= 0) {
                sentences.add(current.toString().strip());
                current.setLength(0);
                continue;
            }
            // 英文句号：后面是空白/结尾，且前一个字符不是数字才算句末
            if (c == '.' && isSentenceDot(text, i)) {
                sentences.add(current.toString().strip());
                current.setLength(0);
            }
        }
        if (current.length() > 0) {
            String tail = current.toString().strip();
            if (!tail.isEmpty()) {
                sentences.add(tail);
            }
        }
        sentences.removeIf(String::isEmpty);
        return sentences;
    }

    private static boolean isSentenceDot(String text, int index) {
        boolean nextOk = index + 1 >= text.length() || Character.isWhitespace(text.charAt(index + 1));
        if (!nextOk) {
            return false;
        }
        if (index == 0) {
            return true;
        }
        char prev = text.charAt(index - 1);
        return !Character.isDigit(prev);
    }

    /**
     * 在一个超长句子内部找断点（硬切用）。
     *
     * <p>从 {@code maxChars} 往前找最近的弱/强断点，找不到就退到最近的空白，
     * 再找不到才在 {@code maxChars} 处硬切。返回切点下标（不含）。</p>
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     * @param maxChars 单块字符上限（超过则硬切并记警告）
     */
    public static int cutIndex(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text.length();
        }
        int minKeep = (int) (maxChars * 0.6);
        for (int i = maxChars; i > minKeep; i--) {
            char c = text.charAt(i - 1);
            if (STRONG.indexOf(c) >= 0 || WEAK.indexOf(c) >= 0) {
                return i;
            }
        }
        for (int i = maxChars; i > minKeep; i--) {
            if (Character.isWhitespace(text.charAt(i - 1))) {
                return i;
            }
        }
        return maxChars;
    }
}

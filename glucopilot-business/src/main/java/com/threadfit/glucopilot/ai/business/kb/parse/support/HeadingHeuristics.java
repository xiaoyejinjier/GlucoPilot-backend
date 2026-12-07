package com.threadfit.glucopilot.ai.business.kb.parse.support;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 标题启发式：在"文档没有显式声明样式"时判断哪一行是标题、是第几级。
 *
 * <h2>为什么要三条一起看</h2>
 * 只看字号会把封面的大字标题、图注、甚至页脚的页码字号都当成标题；
 * 只看长度会把所有短句都当标题。三条件同时成立（字号明显更大 + 行短 + 不像一句话）
 * 才会命中，代价是<b>漏判</b>若干真标题——这比"把正文当标题"危害小：
 * 漏判只是面包屑少一层，误判会让切片在句子中间断开、引用指向错误的小节。
 *
 * <p>纯静态工具：解析器要保持纯函数，不注入 Spring。</p>
 */
public final class HeadingHeuristics {

    /** 标题最大字符数：超过这个长度的"大字"多半是封面标语或图注。 */
    public static final int MAX_HEADING_CHARS = 40;

    /** 字号相对正文中位数的倍数阈值。 */
    public static final double SIZE_RATIO = 1.2;

    private static final Pattern NUMBERED = Pattern.compile(
            "^(\\d+(\\.\\d+){0,3}|[一二三四五六七八九十]+[、.．]|第[一二三四五六七八九十百]+[章节条款]|chapter\\s+\\d+|appendix\\s+[a-z])",
            Pattern.CASE_INSENSITIVE);

    private static final String SENTENCE_PUNCT = "。！？；.!?;";

    private HeadingHeuristics() {
    }

    /**
     * 中位数（空列表返回 0）。用中位数而不是平均数：一页里几个大字号标题不该把"正文基准"抬高。
     * @param values 候选值（按方法说明）
     */
    public static double median(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return 0d;
        }
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compare);
        int mid = sorted.size() / 2;
        if (sorted.size() % 2 == 1) {
            return sorted.get(mid);
        }
        return (sorted.get(mid - 1) + sorted.get(mid)) / 2d;
    }

    /**
     * 是否像一句话（以句末标点结尾）。
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static boolean endsWithSentencePunct(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        char last = text.charAt(text.length() - 1);
        return SENTENCE_PUNCT.indexOf(last) >= 0;
    }

    /**
     * 是否带编号（「3.1」「二、」「第三章」「Chapter 3」）——编号是标题的强信号。
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static boolean looksNumbered(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return NUMBERED.matcher(text.trim()).find();
    }

    /**
     * 综合判定。
     *
     * @param fontSize  该行字号
     * @param bodySize  正文中位字号（调用方按整篇或整页算）
     * @param text      该行文本
     * @param fontSize 字号（pt）
     * @param bodySize 正文字号（pt），用于判定标题相对大小
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static boolean isHeadingLike(double fontSize, double bodySize, String text) {
        if (text == null) {
            return false;
        }
        String line = text.strip();
        if (line.isEmpty() || line.length() > MAX_HEADING_CHARS) {
            return false;
        }
        if (endsWithSentencePunct(line)) {
            return false;
        }
        boolean bigger = bodySize > 0 && fontSize >= bodySize * SIZE_RATIO;
        // 编号 + 行短 + 不超长，即使字号与正文一致也接受：很多文档用加粗而非放大来做三级标题
        return bigger || looksNumbered(line);
    }

    /**
     * 从字号推层级：最大的标题算一级，逐级下降。
     *
     * @param fontSize 该行字号
     * @param maxSize  标题中出现的最大字号
     * @param fontSize 字号（pt）
     * @param maxSize 尺寸上限（字节）
     */
    public static int levelFor(double fontSize, double maxSize) {
        if (maxSize <= 0) {
            return 1;
        }
        double ratio = fontSize / maxSize;
        if (ratio >= 0.95) {
            return 1;
        }
        if (ratio >= 0.8) {
            return 2;
        }
        return 3;
    }

    /**
     * 从编号推层级：「3.1.2」→3、「3.1」→2、「3」「第三章」→1。
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static int levelFromNumbering(String text) {
        if (text == null) {
            return 0;
        }
        String line = text.trim();
        int dot = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '.') {
                dot++;
            } else if (!Character.isDigit(c) && dot > 0) {
                break;
            } else if (!Character.isDigit(c)) {
                return 0;
            }
        }
        return dot == 0 ? 0 : Math.min(dot + 1, 3);
    }
}

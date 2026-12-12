package com.threadfit.glucopilot.ai.business.kb.eval.support;

/**
 * 解析判定模型输出的一行 {@code verdict：X} 与一行 {@code reason：…}。
 *
 * <p>为什么不用 JSON：提示词模板（StringTemplate）把成对花括号当变量表达式，V22/V27 两次启动失败
 * 都是这么来的；审核与问诊摘要都改成了行式字段，这里沿用同一约定。</p>
 *
 * <p>解析失败不许「当通过」：{@link #parse(String)} 在判定词无法识别时返回 {@code verdict == null}，
 * 由调用方记 {@link KbEvalVerdict#FABRICATED} 并标注 {@code parse_failed}。</p>
 */
public final class KbEvalVerdictParser {

    /** reason 落库列是 varchar(500)，留出中文标点与转义余量后按 400 截断。 */
    static final int MAX_REASON_CHARS = 400;

    private KbEvalVerdictParser() {
    }

    /**
     * 一次判定的解析产物。
     *
     * @param verdict 识别到的判定；解析失败为 null
     * @param reason  判定理由（可能为空串，已被截断）
     */
    public record Parsed(KbEvalVerdict verdict, String reason) {

        /** 是否解析成功。 */
        public boolean ok() {
            return verdict != null;
        }
    }

    /**
     * 解析模型输出。
     *
     * <p>容忍：中英文冒号、全角等号、Markdown 列表前缀（{@code - }）、大小写、字段名前后空白。
     * 只认第一次出现的 verdict 行，避免 reason 里复述判定词时被误取。</p>
     *
     * @param raw 模型原始输出，可为 null
     * @return 解析结果，永不为 null
     */
    public static Parsed parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new Parsed(null, "");
        }
        String verdictToken = null;
        String reason = "";
        for (String line : raw.split("\\R")) {
            String normalized = line.strip().replace("**", "");
            if (normalized.startsWith("- ") || normalized.startsWith("* ")) {
                normalized = normalized.substring(2).strip();
            }
            int sep = indexOfSeparator(normalized);
            if (sep <= 0) {
                continue;
            }
            String key = normalized.substring(0, sep).trim().toLowerCase(java.util.Locale.ROOT);
            String value = normalized.substring(sep + 1).trim();
            if (verdictToken == null && ("verdict".equals(key) || "判定".equals(key) || "结论".equals(key))) {
                verdictToken = value;
            } else if (reason.isEmpty() && ("reason".equals(key) || "理由".equals(key) || "依据".equals(key))) {
                reason = cut(value, MAX_REASON_CHARS);
            }
        }
        if (verdictToken == null) {
            // 模型偶尔只回一个单词（「SUPPORTED」）。只有「整行就是结论词」时才认，
            // 不去整段文本里找关键词——「无法判断是否 SUPPORTED」这种句子会被误读成通过。
            for (String line : raw.split("\\R")) {
                String candidate = stripDecorations(line);
                if (candidate.isEmpty()) {
                    continue;
                }
                KbEvalVerdict bare = KbEvalVerdict.of(candidate);
                if (bare != null) {
                    verdictToken = candidate;
                }
                break;
            }
        }
        return new Parsed(KbEvalVerdict.of(verdictToken), reason);
    }

    /**
     * 去掉 Markdown 装饰与首尾标点，便于比较整行是否为结论词。
     *
     * @param line 原始行
     * @return 装饰后的文本
     */
    private static String stripDecorations(String line) {
        String value = line.strip().replace("**", "").replace("`", "");
        if (value.startsWith("- ") || value.startsWith("* ")) {
            value = value.substring(2).strip();
        }
        while (!value.isEmpty() && "。．.,，;；:：".indexOf(value.charAt(value.length() - 1)) >= 0) {
            value = value.substring(0, value.length() - 1).strip();
        }
        return value;
    }

    /**
     * 找字段名与值之间的分隔符位置。
     *
     * @param line 已去空白的单行
     * @return 分隔符下标；没有分隔符返回 -1
     */
    private static int indexOfSeparator(String line) {
        int colon = line.indexOf(':');
        int fullColon = line.indexOf('：');
        int equal = line.indexOf('=');
        int best = -1;
        for (int candidate : new int[] {colon, fullColon, equal}) {
            if (candidate >= 0 && (best < 0 || candidate < best)) {
                best = candidate;
            }
        }
        return best;
    }

    /**
     * 按字符数截断（不切半个代理对，中英文一视同仁）。
     *
     * @param value  原值
     * @param maxLen 上限
     * @return 截断后的字符串
     */
    private static String cut(String value, int maxLen) {
        if (value.length() <= maxLen) {
            return value;
        }
        int end = maxLen;
        if (Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }
}

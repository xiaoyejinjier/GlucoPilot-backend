package com.threadfit.glucopilot.ai.business.speech.support;

import lombok.extern.slf4j.Slf4j;

import java.util.regex.Pattern;

/**
 * 把「给人看的 Markdown 回答」变成「适合念出来的句子」。
 *
 * <h2>为什么必须有这一层</h2>
 * 模型回答里大量结构是视觉表达，念出来是噪音：表格竖线会读成"竖线、竖线"，
 * 代码块会把符号逐个念出来，`**加粗**` 会读出星号，链接会念整条 URL。
 * 播报只关心"这句话是什么"，所以这里把结构全部剥掉、只留语义文本。
 *
 * <h2>边界</h2>
 * <ul>
 *   <li>纯函数：不查库、不出网、不读时间，方便单测（见 {@code SpeechTextSanitizerTest}）。</li>
 *   <li>不做"改写"：只做删除与单位替换，不改变原句的医疗表述——播报内容必须与文字一致。</li>
 *   <li>超过上限时在句号处截断，不硬切分词，避免念出半个词。</li>
 * </ul>
 */
@Slf4j
public final class SpeechTextSanitizer {

    /** 围栏代码块：整块丢弃（代码念出来没有意义）。 */
    private static final Pattern FENCED_CODE = Pattern.compile("```[\\s\\S]*?```");

    /** Markdown 表格行：以竖线开头且结尾的行。 */
    private static final Pattern TABLE_ROW = Pattern.compile("(?m)^\\s*\\|.*\\|\\s*$");

    /** 表格分隔行（|---|:--:|）。 */
    private static final Pattern TABLE_DIVIDER = Pattern.compile("(?m)^\\s*\\|?[\\s:|-]{3,}\\|?\\s*$");

    /** 图片与链接：保留可见文字，丢掉地址。 */
    private static final Pattern LINK = Pattern.compile("!?\\[([^\\]]*)]\\([^)]*\\)");

    /** 行内代码：保留内容，去掉反引号。 */
    private static final Pattern INLINE_CODE = Pattern.compile("`([^`]*)`");

    /** 标题井号。 */
    private static final Pattern HEADING = Pattern.compile("(?m)^#{1,6}\\s*");

    /** 列表符号（- * + 1. 1)）。 */
    private static final Pattern LIST_MARK = Pattern.compile("(?m)^\\s*(?:[-*+]|\\d{1,2}[.)])\\s+");

    /** 强调符号（** __ ~~）。 */
    private static final Pattern EMPHASIS = Pattern.compile("[*_~]{1,4}");

    /** 表情与不可打印字符：念不出来。 */
    private static final Pattern NOISE = Pattern.compile("[\\p{So}\\p{Cn}\\uFE0F]");

    /** 连续空白（含全角空格）。 */
    private static final Pattern SPACE = Pattern.compile("[ \\t\\u3000]{2,}");

    /** 连续换行。 */
    private static final Pattern NEWLINE = Pattern.compile("\\n+");

    /** 句末标点连写（换行转换后可能出现「。。」）。 */
    private static final Pattern DOUBLE_END = Pattern.compile("([。！？；])\\1+");

    private SpeechTextSanitizer() { }

    /**
     * 清洗文本并在句末标点处截断。
     *
     * @param raw      模型原始回答，可为 null
     * @param maxChars 合成上限（字符数）；小于等于 0 表示不截断
     * @return 可直接送 TTS 的文本；没有任何可念内容时返回空串（调用方据此拒绝）
     */
    public static String clean(String raw, int maxChars) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = FENCED_CODE.matcher(raw).replaceAll("\n");
        // 先删分隔行再删数据行：分隔行里没有文字，留着会被当成一句竖线
        text = TABLE_DIVIDER.matcher(text).replaceAll("");
        text = TABLE_ROW.matcher(text).replaceAll("");
        text = LINK.matcher(text).replaceAll("$1");
        text = INLINE_CODE.matcher(text).replaceAll("$1");
        text = HEADING.matcher(text).replaceAll("");
        text = LIST_MARK.matcher(text).replaceAll("");
        text = EMPHASIS.matcher(text).replaceAll("");
        text = NOISE.matcher(text).replaceAll("");
        text = readOutUnits(text);
        // 段落换行等于一次停顿；用句号代替，避免 TTS 把换行读成"回车"
        text = NEWLINE.matcher(text).replaceAll("。");
        text = DOUBLE_END.matcher(text).replaceAll("$1");
        text = SPACE.matcher(text).replaceAll(" ");
        text = text.replaceAll("^[\\s。，、；：]+", "").trim();
        text = text.replaceAll("[\\s。，、；：]+$", "").trim();
        if (text.isEmpty()) {
            return "";
        }
        return maxChars > 0 ? cutAtSentence(text, maxChars) : text;
    }

    /**
     * 把符号读法换成中文，否则 TTS 会念成"斜杠"或直接跳过。
     *
     * <p>只替换有明确读法的单位；普通分数（如 1/2 杯）保持原样，避免读成"1 每 2 杯"。
     */
    private static String readOutUnits(String text) {
        return text
                .replaceAll("(?i)mmol/L", "毫摩尔每升")
                .replaceAll("(?i)mg/dL", "毫克每分升")
                .replaceAll("(?i)g/100g", "克每百克")
                .replaceAll("(?i)kg/m2", "公斤每平方米");
    }

    /**
     * 在 {@code maxChars} 以内找最后一个句末标点截断。
     *
     * <p>找不到标点（长句或列表）才硬切——硬切也保证不超限，宁可少念半句也不拖长音频。
     *
     * <p>截断一定是**丢内容**，所以记一条 warn：真出现「播报念到一半停住」时，
     * 先来这里看是不是上限设小了（历史上 600 字上限就吞掉了一条 916 字回答的后半截）。
     */
    private static String cutAtSentence(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        log.warn("播报文本超过上限，按句截断：{} → 最多 {} 字（详情见 ai.speech.tts.max-chars）",
                text.length(), maxChars);
        String head = text.substring(0, maxChars);
        int lastEnd = -1;
        for (char mark : new char[] {'。', '！', '？', '；', '!', '?', ';'}) {
            int index = head.lastIndexOf(mark);
            if (index > lastEnd) {
                lastEnd = index;
            }
        }
        if (lastEnd >= 20) {
            return head.substring(0, lastEnd + 1).trim();
        }
        return head.trim();
    }
}

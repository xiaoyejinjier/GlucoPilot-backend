package com.threadfit.glucopilot.ai.business.speech.support;

import java.util.ArrayList;
import java.util.List;

/**
 * 把一段播报文本切成若干「可以单独合成」的小段。
 *
 * <h2>为什么一定要切</h2>
 * 一次合成 600 字的中文，回传的是几分钟、几十兆的音频：小程序下载会超时，
 * 长音频在 {@code InnerAudioContext} 上播到一半容易中止，缓存粒度也太粗（改一个字整段失效）。
 * 切成 ≤120 字的小段后，每段 10~30 秒、几百 KB，下载快、可顺序连播、单段失败只重试单段。
 *
 * <h2>切分规则（按优先级）</h2>
 * <ol>
 *   <li>先在句末标点处断开（{@code 。！？!?…；;} 与换行），标点留在段尾；</li>
 *   <li>再贪心合并相邻句子，只要加进来不超 {@code maxChars}；</li>
 *   <li>单句本身就超长时，退到逗号/顿号/冒号处断开；</li>
 *   <li>连逗号都没有的极端长串，按 {@code maxChars} 硬切（宁可断在字中间，也不返回超长段）。</li>
 * </ol>
 *
 * <p>纯函数、无状态：同样的文本与上限一定得到同样的分段，缓存键才稳定。
 */
public final class SpeechTextSegmenter {

    /** 句末标点：出现即断开。 */
    private static final String SENTENCE_ENDS = "。！？!?…；;\n";

    /** 次级标点：单句超长时才用。 */
    private static final String CLAUSE_ENDS = "，,、：:";

    /** 低于这个长度的尾巴并进上一段，避免「。好的」这种独立成段的碎片。 */
    private static final int MIN_TAIL = 24;

    /** 段长下限，防止配置成 5 之类把句子打碎。 */
    private static final int MIN_LIMIT = 20;

    private SpeechTextSegmenter() {
    }

    /**
     * 切分入口（单一上限）：所有段用同一个 {@code maxChars}。
     *
     * @param text     已清洗的播报文本（可能为 null / 空白）
     * @param maxChars 单段字符上限；小于 20 时按 20 处理
     * @return 按顺序排列的段；文本为空时返回空列表
     */
    public static List<String> split(String text, int maxChars) {
        return split(text, maxChars, maxChars);
    }

    /**
     * 切分入口（首段更短）：第一段按 {@code firstMaxChars} 切，其余按 {@code maxChars}。
     *
     * <h2>为什么首段要单独设上限</h2>
     * 首段决定「点播报后多久出声」：上游合成一段要 3~6 秒，用 240 字切首段就是 6 秒的等待，
     * 而 80 字的首段 3 秒内就能出声，剩下的由客户端边播边预取（这是流式 TTS 的通用做法）。
     *
     * @param text          已清洗的播报文本（可能为 null / 空白）
     * @param firstMaxChars 首段字符上限；小于 20 时按 20 处理
     * @param maxChars      其余段字符上限；小于 20 时按 20 处理
     * @return 按顺序排列的段；文本为空时返回空列表
     */
    public static List<String> split(String text, int firstMaxChars, int maxChars) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        int firstLimit = Math.max(MIN_LIMIT, firstMaxChars);
        int limit = Math.max(MIN_LIMIT, maxChars);
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String sentence : sentences(text)) {
            // 首段还没落地时用较紧的上限，落地后换回常规上限
            int currentLimit = out.isEmpty() ? firstLimit : limit;
            for (String piece : clamp(sentence, currentLimit)) {
                currentLimit = out.isEmpty() ? firstLimit : limit;
                if (current.length() > 0 && current.length() + piece.length() > currentLimit) {
                    out.add(current.toString());
                    current.setLength(0);
                    currentLimit = limit;
                }
                current.append(piece);
                if (current.length() >= currentLimit) {
                    out.add(current.toString());
                    current.setLength(0);
                }
            }
        }
        if (current.length() > 0) {
            if (!out.isEmpty() && current.length() < MIN_TAIL) {
                out.set(out.size() - 1, out.get(out.size() - 1) + current);
            } else {
                out.add(current.toString());
            }
        }
        return out;
    }

    /**
     * 按句末标点切句，标点跟随前一句。
     *
     * @param text 原始文本
     * @return 句子列表（去掉首尾空白，空句丢弃）
     */
    private static List<String> sentences(String text) {
        List<String> result = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (SENTENCE_ENDS.indexOf(text.charAt(i)) < 0) {
                continue;
            }
            int end = i + 1;
            // 连续的标点（"……"、"？!"）一起归到这一句
            while (end < text.length() && SENTENCE_ENDS.indexOf(text.charAt(end)) >= 0) {
                end++;
            }
            addSentence(result, text.substring(start, end));
            start = end;
            i = end - 1;
        }
        if (start < text.length()) {
            addSentence(result, text.substring(start));
        }
        return result;
    }

    /**
     * 收下一句：去空白，空的丢掉。
     *
     * @param target 结果集合
     * @param raw    原始句子
     */
    private static void addSentence(List<String> target, String raw) {
        String trimmed = raw.strip();
        if (!trimmed.isEmpty()) {
            target.add(trimmed);
        }
    }

    /**
     * 把一句压到上限之内：先按次级标点，最后硬切。
     *
     * @param sentence 单句
     * @param limit    单段上限
     * @return 若干片段，按原顺序
     */
    private static List<String> clamp(String sentence, int limit) {
        if (sentence.length() <= limit) {
            return List.of(sentence);
        }
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String clause : clauses(sentence)) {
            if (clause.length() > limit) {
                // 连次级标点都救不了：先吐掉手头的，再按长度硬切
                if (current.length() > 0) {
                    out.add(current.toString());
                    current.setLength(0);
                }
                for (int i = 0; i < clause.length(); i += limit) {
                    out.add(clause.substring(i, Math.min(clause.length(), i + limit)));
                }
                continue;
            }
            if (current.length() > 0 && current.length() + clause.length() > limit) {
                out.add(current.toString());
                current.setLength(0);
            }
            current.append(clause);
        }
        if (current.length() > 0) {
            out.add(current.toString());
        }
        return out;
    }

    /**
     * 按次级标点切分句，标点跟随前一段。
     *
     * @param sentence 单句
     * @return 分句列表
     */
    private static List<String> clauses(String sentence) {
        List<String> result = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < sentence.length(); i++) {
            if (CLAUSE_ENDS.indexOf(sentence.charAt(i)) < 0) {
                continue;
            }
            int end = i + 1;
            while (end < sentence.length() && CLAUSE_ENDS.indexOf(sentence.charAt(end)) >= 0) {
                end++;
            }
            String piece = sentence.substring(start, end);
            if (!piece.isEmpty()) {
                result.add(piece);
            }
            start = end;
            i = end - 1;
        }
        if (start < sentence.length()) {
            String tail = sentence.substring(start);
            if (!tail.isEmpty()) {
                result.add(tail);
            }
        }
        return result;
    }
}

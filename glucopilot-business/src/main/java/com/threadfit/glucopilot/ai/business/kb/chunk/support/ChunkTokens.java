package com.threadfit.glucopilot.ai.business.kb.chunk.support;

/**
 * 切片用的 token 估算（与对话链路的 {@code ai.support.TokenEstimator} 同口径）。
 *
 * <h2>为什么不注入既有的 {@code TokenEstimator}</h2>
 * 那个类是 Spring Bean，带 EWMA 校准状态；切片必须是纯函数（同一份块序列、同一套参数，
 * 任何时候跑出同样的结果），否则"重建索引"会得到与上次不同的块边界，
 * {@code content_hash} 全变、向量全废。
 *
 * <h2>为什么是 1 token/汉字</h2>
 * 参考实现用 1.5（切片设计 R4 批评过：DeepSeek/Qwen 中文实际约 0.6~0.8，1.5 高估近 2 倍，
 * 导致同样 token 预算下只装一半内容）。这里取 1.0：略高估（安全侧，块不会超模型窗口），
 * 又与仓库其它地方的估算口径一致，避免"同一个文档在对话里和在知识库里算出的 token 不一样"。
 */
public final class ChunkTokens {

    private ChunkTokens() {
    }

    /**
     * 估算一段文本的 token 数：CJK 1/字，其余非空白 0.25/字符。
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double raw = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                continue;
            }
            raw += isCjk(cp) ? 1.0 : 0.25;
        }
        return (int) Math.ceil(raw);
    }

    /** 是否按 CJK 计价（汉字、假名、谚文、以及全角标点）。 */
    private static boolean isCjk(int cp) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(cp);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
                || block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA
                || block == Character.UnicodeBlock.HANGUL_SYLLABLES;
    }
}

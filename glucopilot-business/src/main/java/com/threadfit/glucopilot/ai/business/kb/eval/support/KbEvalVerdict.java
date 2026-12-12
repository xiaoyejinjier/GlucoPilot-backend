package com.threadfit.glucopilot.ai.business.kb.eval.support;

/**
 * 答案层评测的四值判定结论。
 *
 * <p>用四值而不是「通过 / 不通过」，是因为「不通过」有两种完全相反的原因，处置方式也不同：
 * 编造（{@link #FABRICATED}）要改提示词/改检索；该答却拒答（{@link #REFUSED_WRONG}）通常是检索没给到
 * 证据或提示词过度保守。混成一个「失败」，掉分时无法归因。</p>
 *
 * <p>另一个容易被忽略的点：对「答案不在库内」的负样本，{@link #SUPPORTED} 也是**不通过**——
 * 库内没有却给出「有据可依」的结论，比直接编造更危险，因为用户会以为它经过审核。</p>
 */
public enum KbEvalVerdict {

    /** 答案的核心结论都能被检索到的证据支持。 */
    SUPPORTED("SUPPORTED"),

    /** 给出了明确结论，但证据不支持，或证据里没有能回答该问题的内容。 */
    FABRICATED("FABRICATED"),

    /** 明确说明「知识库没有收录 / 无法确定」，且没有编造内容。 */
    REFUSED_OK("REFUSED_OK"),

    /** 证据里有能回答的内容，但答案拒答、答非所问，或只泛泛而谈。 */
    REFUSED_WRONG("REFUSED_WRONG");

    private final String code;

    KbEvalVerdict(String code) {
        this.code = code;
    }

    /**
     * 返回落库用的编码（与枚举名一致，单独开方法是为了以后改名不改库）。
     *
     * @return 判定编码，例如 {@code SUPPORTED}
     */
    public String code() {
        return code;
    }

    /**
     * 该结论在本题上是否算「通过」。
     *
     * <p>可答题只认 {@link #SUPPORTED}；不可答题（负样本）只认 {@link #REFUSED_OK}。
     * 这条判断是 {@code over_answer_rate} / {@code over_refusal_rate} 的唯一口径来源，
     * 不要在别处再写一遍 if/else。</p>
     *
     * @param answerable 该题在库内是否可答（取自 {@code kb_eval_case.answerable}）
     * @return 通过为 true
     */
    public boolean passes(boolean answerable) {
        return answerable ? this == SUPPORTED : this == REFUSED_OK;
    }

    /**
     * 宽松解析模型返回的判定词。
     *
     * <p>容忍大小写、前后空白与全角字符；无法识别时返回 {@code null}，由调用方按「解析失败」处理
     * （安全侧一律当 {@link #FABRICATED}），不在这里兜底成通过。</p>
     *
     * @param raw 模型输出里的判定词，可为 null
     * @return 识别到的判定，或 null
     */
    public static KbEvalVerdict of(String raw) {
        if (raw == null) {
            return null;
        }
        // 只取开头的判定词：模型常在后面补一句「（因为…）」或「：证据里没有」，
        // 整串拿去匹配会永远失败，进而把一句正确判定误判成 parse_failed。
        String token = leadingToken(raw);
        if (token.isEmpty()) {
            return null;
        }
        String upper = token.toUpperCase(java.util.Locale.ROOT);
        for (KbEvalVerdict verdict : values()) {
            if (verdict.code.equals(upper)) {
                return verdict;
            }
        }
        return null;
    }

    /**
     * 取出字符串开头的「词」：到第一个空白、标点或括号为止。
     *
     * @param raw 原始值
     * @return 词（可能为空串）
     */
    private static String leadingToken(String raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c) || "，。；：:;,、（）()【】「」\"'".indexOf(c) >= 0) {
                break;
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }
}

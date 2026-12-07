package com.threadfit.glucopilot.ai.business.kb.chunk;

/**
 * 切片参数。
 *
 * <h2>为什么全是 token 而不是字符</h2>
 * 块的大小上限本质是"喂给 embedding 与放回对话的量"，这两件事都按 token 计费。
 * 用字符数会在中英混排的文档上严重失真（同一段中文与英文的 token 数差 3~4 倍）。
 *
 * <h2>为什么有 target 与 max 两个上限</h2>
 * {@code targetTokens} 是"攒到这里就该切了"的软目标，{@code maxTokens} 是硬上限：
 * 一句话可能本身就超过 target（长句、表格行），这时允许单一单元把块撑到 max 以内；
 * 连 max 都超过才硬切。
 *
 * @param targetTokens  软目标（默认 380）
 * @param maxTokens     硬上限（默认 600），embedding 输入与召回后注入都按它控制
 * @param overlapTokens 相邻块的重叠（默认 80）：跨块的问题需要上下文时才不至于断章
 * @param minTokens     最小块（默认 40）：比这更短的块并入前一块，避免"一句话一块"
 * @param maxChars      字符硬闸（默认 1400）：防极端情况（无标点的长串）把块撑爆
 * @param force         强制策略；{@code null} 时按块类型自动判定
 */
public record ChunkOptions(
        int targetTokens,
        int maxTokens,
        int overlapTokens,
        int minTokens,
        int maxChars,
        Strategy force) {

    /** 默认参数（切片设计 C1：380 / 600 / 80 / 40 / 1400）。 */
    public static ChunkOptions defaults() {
        return new ChunkOptions(380, 600, 80, 40, 1400, null);
    }

    public ChunkOptions {
        if (targetTokens < 32) {
            throw new IllegalArgumentException("targetTokens 太小：" + targetTokens);
        }
        if (maxTokens < targetTokens) {
            throw new IllegalArgumentException("maxTokens 不能小于 targetTokens：" + maxTokens + " < " + targetTokens);
        }
        if (overlapTokens < 0 || overlapTokens >= targetTokens) {
            throw new IllegalArgumentException("overlapTokens 必须在 [0, targetTokens) 内：" + overlapTokens);
        }
        if (minTokens < 0 || minTokens > targetTokens) {
            throw new IllegalArgumentException("minTokens 必须在 [0, targetTokens] 内：" + minTokens);
        }
        if (maxChars < maxTokens) {
            // 一个汉字约 1 token，若 maxChars 比 maxTokens 还小，中文字符会先撞字符闸，
            // 导致 token 上限形同虚设——这通常是配错了，直接拒绝
            throw new IllegalArgumentException("maxChars 不能小于 maxTokens：" + maxChars + " < " + maxTokens);
        }
    }

    /**
     * 覆盖强制策略。
     * @param strategy 切片策略（SECTION / TABLE / CODE）
     */
    public ChunkOptions withForce(Strategy strategy) {
        return new ChunkOptions(targetTokens, maxTokens, overlapTokens, minTokens, maxChars, strategy);
    }
}

package com.threadfit.glucopilot.ai.business.kb.chunk;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;

import java.util.List;

/**
 * 切片器：把解析出来的块序列切成检索单元。
 *
 * <p>契约：纯函数。同一份块序列 + 同一套参数 ⇒ 完全相同的切点与 {@code contentHash}。
 * 这条契约是"重建索引不产生无谓 diff"的前提，所以实现里不允许使用时间、随机数、哈希表遍历顺序。</p>
 */
public interface Chunker {

    /**
     * @param blocks  解析结果（{@link Block} 序列）
     * @param options 参数
     * @return 切片结果（按 chunkIndex 顺序）
     */
    List<DraftChunk> chunk(List<Block> blocks, ChunkOptions options);

    /** 用默认参数切片。 */
    default List<DraftChunk> chunk(List<Block> blocks) {
        return chunk(blocks, ChunkOptions.defaults());
    }
}

package com.threadfit.glucopilot.ai.business.kb.index.service.impl;

import com.threadfit.glucopilot.ai.business.kb.chunk.DraftChunk;
import com.threadfit.glucopilot.ai.business.kb.index.entity.KbChunk;
import com.threadfit.glucopilot.ai.business.kb.index.entity.KbDocVersion;
import com.threadfit.glucopilot.ai.business.kb.index.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.index.mapper.KbDocVersionMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管道的**两个短事务**：落块、置 READY。
 *
 * <h2>为什么把事务从管道类里拆出来</h2>
 * {@code @Transactional} 靠代理生效，同类内部方法调用不会过代理——写在
 * {@code KbIndexPipelineServiceImpl} 里自我调用等于没写事务（这类 bug 不报错，只是不回滚）。
 * 拆成一个独立 Bean 之后，事务边界在结构上就是明确的：解析、切块、调模型都在事务外，
 * 只有"写 MySQL"这两段在事务内。
 *
 * <h2>为什么落块要按 {@code content_hash} 对比</h2>
 * 重解析同一份文档很常见（改了错别字、换了 parser 版本）。整表删了重建会让所有 chunk id 变化，
 * 于是：已有引用断链、向量全部重算（浪费），日志里也看不出"到底改了什么"。
 * 按 {@code chunk_index} 对齐 + 比 hash，只覆盖真正变了的那几块——其余块 id 与
 * {@code vector_state=READY} 原样保留。
 */
@Component
@RequiredArgsConstructor
public class KbIndexWriter {

    private static final Logger LOG = LoggerFactory.getLogger(KbIndexWriter.class);

    private final KbChunkMapper chunkMapper;

    private final KbDocVersionMapper versionMapper;

    /**
     * 把一个版本的切块结果落库（短事务），并回写版本行的块数/token 合计。
     *
     * <p>三步：按 index 对齐（hash 相同不动、不同则覆盖并回落 PENDING）、插新增块、
     * 删掉"新正文里已经不存在"的尾部块。返回<b>本次版本的全部分块</b>（含复用的旧块），
     * 顺序与 {@code drafts} 一致——管道后面要靠它把向量写进 PG。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public List<KbChunk> persistChunks(KbDocVersion version, List<DraftChunk> drafts) {
        long docId = version.getDocId();
        int docVersion = version.getDocVersion();

        Map<Integer, KbChunk> existing = new HashMap<>();
        for (KbChunk chunk : chunkMapper.selectByDocVersion(docId, docVersion)) {
            existing.put(chunk.getChunkIndex(), chunk);
        }

        List<KbChunk> persisted = new ArrayList<>(drafts.size());
        int reused = 0;
        int refreshed = 0;
        int inserted = 0;
        for (DraftChunk draft : drafts) {
            KbChunk current = existing.get(draft.chunkIndex());
            if (current != null && draft.contentHash().equals(current.getContentHash())) {
                persisted.add(current);
                reused++;
                continue;
            }
            if (current != null) {
                apply(current, draft);
                chunkMapper.updateContent(current);
                persisted.add(current);
                refreshed++;
                continue;
            }
            KbChunk fresh = new KbChunk();
            fresh.setDocId(docId);
            fresh.setDocVersion(docVersion);
            fresh.setChunkState("ACTIVE");
            fresh.setVectorState("PENDING");
            fresh.setEdited(0);
            apply(fresh, draft);
            chunkMapper.insert(fresh);
            persisted.add(fresh);
            inserted++;
        }

        int removed = chunkMapper.deleteFromIndex(docId, docVersion, drafts.size());
        int active = chunkMapper.countActive(docId, docVersion);
        int tokens = drafts.stream().mapToInt(DraftChunk::tokenEstimate).sum();
        versionMapper.updateCounts(version.getId(), active, tokens);
        LOG.info("知识库分块已落库 docId={} version={} 共={} 新增={} 覆盖={} 复用={} 删除={} tokens={}",
                docId, docVersion, active, inserted, refreshed, reused, removed, tokens);
        return persisted;
    }

    /**
     * 标记这些块的向量已进 PG（短事务）。
     *
     * <p>为什么单独一个事务：一批 50 块的 PG upsert 成功了才置 READY。若把置 READY 与
     * 下一批的 upsert 放同一个事务，PG 侧失败会让已成功的 MySQL 更新白白回滚，
     * 下次重算多花钱；反之若先置 READY 再写 PG，崩溃会留下"说 READY 其实没有"的块，
     * 检索时永远查不到、也没人发现。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public int markReady(Collection<Long> chunkIds, String embedModel) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return 0;
        }
        return chunkMapper.markReady(chunkIds, embedModel);
    }

    private void apply(KbChunk target, DraftChunk draft) {
        target.setChunkIndex(draft.chunkIndex());
        target.setHeadingPath(draft.headingPath());
        target.setContent(draft.content());
        target.setContentHash(draft.contentHash());
        target.setTokenEstimate(draft.tokenEstimate());
        target.setCharCount(draft.charCount());
        target.setStrategy(draft.strategy() == null ? null : draft.strategy().name());
        target.setBlockFrom(draft.blockFrom());
        target.setBlockTo(draft.blockTo());
        target.setPageFrom(draft.pageFrom());
        target.setPageTo(draft.pageTo());
    }
}

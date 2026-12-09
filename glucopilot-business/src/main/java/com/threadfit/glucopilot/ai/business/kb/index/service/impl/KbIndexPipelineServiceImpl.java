package com.threadfit.glucopilot.ai.business.kb.index.service.impl;

import com.threadfit.glucopilot.ai.business.kb.chunk.DraftChunk;
import com.threadfit.glucopilot.ai.business.kb.embed.EmbeddingFailure;
import com.threadfit.glucopilot.ai.business.kb.embed.KbEmbeddingClient;
import com.threadfit.glucopilot.ai.business.kb.embed.KbEmbeddingException;
import com.threadfit.glucopilot.ai.business.kb.index.dto.KbIndexResult;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbChunk;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDocVersion;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbIndexTask;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbIndexTaskMapper;
import com.threadfit.glucopilot.ai.business.kb.index.service.KbIndexPipelineService;
import com.threadfit.glucopilot.ai.business.kb.index.support.KbDocumentSource;
import com.threadfit.glucopilot.ai.business.kb.index.support.KbIndexException;
import com.threadfit.glucopilot.ai.business.kb.index.support.KbIndexFailure;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParsedDocument;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserException;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserRegistry;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVector;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVectorStore;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import lombok.RequiredArgsConstructor;

/**
 * 离线索引管道实现：**解析 → 切分 → 落块 → 向量化 → 写 PG → 置 READY**。
 *
 * <h2>事务边界（这是整个类最要紧的约束）</h2>
 * <ol>
 *   <li>领任务：一条条件 UPDATE（不显式开事务，语句本身就是原子的）</li>
 *   <li>解析 + 切分：<b>无事务</b>，可能要几十秒，不能占着连接</li>
 *   <li>落块：短事务（{@link KbIndexWriter#persistChunks}）</li>
 *   <li>向量化：<b>无事务</b>，一次 HTTP 几百毫秒到几秒</li>
 *   <li>写 PG + 置 READY：PG 写入非事务（外部系统），置 READY 是短事务（{@link KbIndexWriter#markReady}）</li>
 * </ol>
 * 反过来说：任何"在事务里调模型"的写法都会把数据库连接按秒占住，池子一满全站就排队。
 *
 * <h2>为什么第 ③ 步必须先于第 ⑤ 步</h2>
 * 先落块的好处是：向量化中途崩溃，块已经在库里、{@code vector_state=PENDING}，
 * 下次重跑直接从未就绪的块继续（<b>断点续算</b>），不用重新解析、也不重复算已就绪的向量。
 *
 * <h2>下架竞态（{@code §4.4}）</h2>
 * 运营在"我们正在向量化"的窗口里把文档下架，会出现：下架动作删了 PG 里的向量 → 我们随后又把
 * 这一批塞回去 → 已下架的内容重新变得可检索。修法是每批写 PG 前<b>回查一次版本状态</b>，
 * 不再可见就清场并放弃（{@code CANCELLED}）。这一次查询很便宜，换掉的是一整类越权检索。
 */
@Service
@ConditionalOnProperty(prefix = "ai.kb", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
    /**
     * <p>离线索引管道：领取任务 → 解析+切分 → 落块 → 分批向量化 → 写 PG 并置就绪。</p>
     * <p>五步的事务边界是本类的核心设计：<ol>
     *   <li>领取与置终态是短事务（条件 UPDATE）；</li>
     *   <li>解析、切分、调 embedding <b>不在事务里</b>——模型调用可能几秒到几十秒，占着连接会拖垮连接池；</li>
     *   <li>落块是短事务（批级）；</li>
     *   <li>写 PG 成功之后才置 READY，反了会出现"标了就绪但没有向量"的假成功。</li>
     * </ol>
     * <p>下架竞态（跑着跑着文档被下架）用"写 PG 前回查 MySQL 状态"处理：不再是 PUBLISHED 就
     * 取消并清场，这是"没有分布式事务但也不会把下架的向量写回去"的关键。</p>
     */
public class KbIndexPipelineServiceImpl implements KbIndexPipelineService {

    private static final Logger LOG = LoggerFactory.getLogger(KbIndexPipelineServiceImpl.class);

    /** 任务类型：全量索引 / 重建 / 下线清场（本轮只实现 INDEX 与 REINDEX，两者走同一条路）。 */
    private static final String REVIEW_PUBLISHED = "PUBLISHED";

    private final KbIndexTaskMapper taskMapper;

    private final KbDocVersionMapper versionMapper;

    private final KbChunkMapper chunkMapper;

    private final KbIndexWriter writer;

    private final KbDocumentSource documentSource;

    private final ParserRegistry parserRegistry;

    private final com.threadfit.glucopilot.ai.business.kb.chunk.Chunker chunker;

    private final KbEmbeddingClient embeddingClient;

    private final KbVectorStore vectorStore;

    private final AiKbProperties properties;

    @Override
    /** {@inheritDoc} */
    /**
     * 执行一条索引任务（五步，顺序不可调换）：
     * 条件领取 → 解析+切分（无事务）→ 短事务落块 → 分批 embedding（无事务）→
     * 回查状态后写 PG 并置 READY（短事务）。
     * <p>失败一律转成 {@link KbIndexException} 并按分类回写任务行；
     * 版本/审阅状态在执行期间变了就置 CANCELLED（不是 FAILED）——
     * 那是"这次不必做了"，不是"做错了"。</p>
     * @return 本次执行的结果（含块数、耗时与失败分类）
     * @param taskId 索引任务 ID（`kb_index_task.id`）
     * @param trigger 触发方式（`publish` / `manual` / `reconcile`，只进日志与审计）
     */
    public KbIndexResult run(long taskId, String trigger) {
        long start = System.currentTimeMillis();
        KbIndexTask task = taskMapper.selectById(taskId);
        if (task == null) {
            LOG.warn("索引任务不存在 taskId={} trigger={}", taskId, trigger);
            return KbIndexResult.notFound(taskId);
        }
        LocalDateTime leaseUntil = taskMapper.selectDbNow().plusSeconds(properties.getIndex().getLeaseSeconds());
        int claimed = taskMapper.claim(taskId, leaseOwner(), leaseUntil);
        if (claimed == 0) {
            LOG.info("索引任务已被领取或已完成 taskId={} status={} attempt={} trigger={}",
                    taskId, task.getStatus(), task.getAttempt(), trigger);
            return KbIndexResult.skipped(taskId, task.getDocId(), task.getDocVersion(), "任务不在可领取状态");
        }
        LOG.info("索引任务开始 taskId={} docId={} version={} attempt={} trigger={}",
                taskId, task.getDocId(), task.getDocVersion(), task.getAttempt() + 1, trigger);
        try {
            return execute(task, start);
        } catch (KbIndexException e) {
            return fail(task, e.failure(), e.getMessage(), start);
        } catch (RuntimeException e) {
            LOG.error("索引任务异常 taskId={}", taskId, e);
            return fail(task, KbIndexFailure.INTERNAL, rootMessage(e), start);
        }
    }

    private KbIndexResult execute(KbIndexTask task, long start) {
        long docId = task.getDocId();
        int docVersion = task.getDocVersion();

        KbDocVersion version = versionMapper.selectByDocAndVersion(docId, docVersion);
        if (version == null) {
            return fail(task, KbIndexFailure.DOC_NOT_FOUND,
                    "版本行不存在 docId=" + docId + " version=" + docVersion, start);
        }
        String stale = staleReason(task, version);
        if (stale != null) {
            return cancel(task, stale, start);
        }

        // ② 解析 + 切分：无事务、无数据库连接占用
        ParsedDocument parsed = parse(version);
        LOG.info("知识库解析完成 docId={} version={} format={} blocks={} chars={} warnings={}",
                docId, docVersion, parsed.format(), parsed.blocks().size(), parsed.stats().chars(),
                parsed.warnings().size());

        List<DraftChunk> drafts;
        try {
            drafts = chunker.chunk(parsed.blocks());
        } catch (RuntimeException e) {
            LOG.error("知识库切分失败 docId={} version={}", docId, docVersion, e);
            return fail(task, KbIndexFailure.INTERNAL, "切分失败：" + rootMessage(e), start);
        }
        if (drafts.isEmpty()) {
            return fail(task, KbIndexFailure.CHUNK_EMPTY, "切分后没有任何内容（原文可能全是噪声）", start);
        }

        // 解析可能花掉几分钟，落块前再确认一次版本没变
        KbDocVersion fresh = versionMapper.selectByDocAndVersion(docId, docVersion);
        stale = fresh == null ? "版本行在解析期间被删除" : staleReason(task, fresh);
        if (stale != null) {
            return cancel(task, stale, start);
        }
        version = fresh;

        // ③ 短事务落块（返回本版本全部分块，含 hash 相同而复用的旧块）
        List<KbChunk> chunks = writer.persistChunks(version, drafts);

        // ④⑤ 分批：算向量 → 回查状态 → 写 PG → 置 READY
        String category = versionMapper.selectCategory(docId);
        int batchSize = Math.max(properties.getIndex().getBatchSize(), 1);
        AtomicInteger ready = new AtomicInteger();
        while (true) {
            List<KbChunk> pending = chunkMapper.selectPendingVectors(docId, docVersion, batchSize);
            if (pending.isEmpty()) {
                break;
            }
            List<String> texts = new ArrayList<>(pending.size());
            for (KbChunk chunk : pending) {
                texts.add(chunk.getContent());
            }
            List<float[]> vectors;
            try {
                vectors = embeddingClient.embedAll(texts);
            } catch (KbEmbeddingException e) {
                return fail(task, embeddingFailure(e.failure()), e.getMessage(), start);
            }

            List<KbVector> rows = new ArrayList<>(pending.size());
            List<Long> ids = new ArrayList<>(pending.size());
            for (int i = 0; i < pending.size(); i++) {
                KbChunk chunk = pending.get(i);
                rows.add(new KbVector(chunk.getId(), docId, docVersion, category, vectors.get(i)));
                ids.add(chunk.getId());
            }

            // ⑤a 回查：这一批的向量写进去之前，版本是否仍然可见（§4.4 下架竞态）
            KbDocVersion beforeWrite = versionMapper.selectByDocAndVersion(docId, docVersion);
            String gone = beforeWrite == null ? "版本行在向量化期间被删除" : staleReason(task, beforeWrite);
            if (gone != null) {
                safeDelete(docId, docVersion);
                return cancel(task, gone + "；已清空该版本的向量", start);
            }

            try {
                vectorStore.upsertAll(embeddingClient.model(), rows);
            } catch (RuntimeException e) {
                LOG.error("向量写入 PG 失败 docId={} version={} 本批={}", docId, docVersion, rows.size(), e);
                return fail(task, KbIndexFailure.PG_WRITE_FAILED, "向量写入失败：" + rootMessage(e), start);
            }
            ready.addAndGet(writer.markReady(ids, embeddingClient.model()));
        }

        // ⑥ 孤儿清理：重切变短时尾部块已被物理删除，它们在 PG 里的向量不再有对应正文。
        // 放在 finishSuccess 之前：即便清理失败也不影响任务成功（下面 catch 掉了）。
        cleanupOrphans(docId, docVersion);

        taskMapper.finishSuccess(task.getId());
        int chunkCount = chunkMapper.countActive(docId, docVersion);
        // ⑥ 旧版本退役：放在"本版本全就绪"之后（见方法注释），顺序错了会出现检索空窗
        retireOlderVersions(docId, docVersion);
        LOG.info("索引任务完成 taskId={} docId={} version={} 块={} 就绪={} 耗时={}ms",
                task.getId(), docId, docVersion, chunkCount, ready.get(), elapsed(start));
        return KbIndexResult.success(task.getId(), docId, docVersion, chunkCount, ready.get(), elapsed(start));
    }

    /**
     * 新版本索引完成后，把同一文档下更旧的已发布版本退役。
     *
     * <p><b>为什么必须在"全就绪"之后</b>：检索侧的可见性（{@code KbDocVersionMapper#selectVisible}）
     * 只认「每个文档最新的、整篇无 PENDING 块的 PUBLISHED 版本」。新版本没就绪时旧版本仍满足条件，
     * 所以检索不受影响；新版本一满足条件就自动接管。若反过来"先退役后索引"，
     * 中间那段就会出现"新版未就绪、旧版已退役"的空窗——文档整体搜不到。</p>
     *
     * <p><b>失败不影响任务结果</b>：可见性查询本身已经保证了正确性（旧版本只是多留一会儿，
     * 因为新版本版本号更大、已就绪，永远优先被选中）。这里只记录，供后续补扫。</p>
     *
     * @param docId      文档 ID
     * @param docVersion 刚刚索引完成的版本号
     */
    private void retireOlderVersions(long docId, int docVersion) {
        int active = chunkMapper.countActive(docId, docVersion);
        int ready = chunkMapper.countReady(docId, docVersion);
        if (active <= 0 || ready != active) {
            // 理论上不该发生（走到这里说明 selectPendingVectors 已经为空），留一条痕迹便于排查
            LOG.warn("跳过旧版本退役：本版本未完全就绪 docId={} version={} 块={} 就绪={}",
                    docId, docVersion, active, ready);
            return;
        }
        try {
            int retired = versionMapper.archiveOlderPublished(docId, docVersion, LocalDateTime.now());
            if (retired > 0) {
                LOG.info("旧版本已退役 docId={} 新版本={} 退役数={}", docId, docVersion, retired);
            }
        } catch (RuntimeException e) {
            LOG.warn("旧版本退役失败 docId={} version={}（检索正确性由可见性查询保证）", docId, docVersion, e);
        }
    }

    private ParsedDocument parse(KbDocVersion version) {
        byte[] bytes = documentSource.load(version);
        String fileName = "doc-" + version.getDocId() + "-v" + version.getDocVersion()
                + "." + (version.getFileType() == null ? "bin" : version.getFileType());
        try {
            // media type 传 null 是刻意的：kb_doc_version 没存 media_type（V107 只有 file_type），
            // 而索引管道是从库里重放的后台任务，没有 HTTP 请求上下文可用。
            // 判定本身不受影响——ParserRegistry 的顺序是 magic → 扩展名 → media type：
            // pdf/docx 靠文件头，md/txt 靠上面按 file_type 拼出的扩展名，media type 只是第三顺位兜底。
            // 代价是少一条 CONTENT_TYPE_MISMATCH 警告（"上报 text/plain、实际是 pdf"这类）。
            // 真要这条信号，正确做法是在上传时（KbDocumentServiceImpl 手上有 media type）落库，而不是在这里编一个。
            return parserRegistry.parse(new ParseSource(bytes, fileName, null));
        } catch (ParserException e) {
            KbIndexFailure failure = KbIndexFailure.fromParse(e.code());
            if (failure == KbIndexFailure.PARSE_NEEDS_OCR) {
                // 扫描件不是故障：给它一句人能执行的话，别让运营以为是系统坏了
                throw new KbIndexException(failure, "原文是扫描件或纯图片，需要先走 OCR 再索引");
            }
            throw new KbIndexException(failure, e.getMessage(), e);
        }
    }

    /**
     * {@code effective_from} 与数据库当前时间比较时容许的误差（秒）。
     *
     * <h2>为什么要容差（真实事故）</h2>
     * 发布时 {@code kb_doc_version.effective_from} 写的是 {@code NOW(3)}（毫秒精度），
     * 而 {@code SELECT CURRENT_TIMESTAMP} 在 DATETIME(0) 上会被截断到秒——同一秒内
     * 「生效时间 09:17:14.293」对比「现在 09:17:14」永远是"还没到生效时间"，
     * 于是发布后立刻跑的索引任务被判 {@code CANCELLED}（终态，不会重试），
     * 文档停在 PUBLISHED 却永远没有向量、检索里查不到。
     * 实测 10 篇语料里有 4 篇就是这样丢的。
     */
    private static final long EFFECTIVE_TOLERANCE_SECONDS = 5;

    /**
     * 任务与版本是否还对得上；返回非 null 即应当取消。
     *
     * <p>三项都比：<b>版本号</b>（任务是不是这一版）、<b>审核状态</b>（还该不该上线）、
     * <b>解析修订号</b>（期间有没有被重新解析/人工改块）。任何一项不等都说明
     * "我们现在算出来的东西已经不是要索引的东西"，继续做只会把过期内容写进检索面。</p>
     */
    private String staleReason(KbIndexTask task, KbDocVersion version) {
        if (!REVIEW_PUBLISHED.equals(version.getReviewState())) {
            return "版本状态为 " + version.getReviewState() + "，只有 PUBLISHED 才建索引";
        }
        if (task.getParsedRevision() != null && version.getParsedRevision() != null
                && !task.getParsedRevision().equals(version.getParsedRevision())) {
            return "解析修订号已变（任务 " + task.getParsedRevision()
                    + " → 版本 " + version.getParsedRevision() + "）";
        }
        LocalDateTime now = taskMapper.selectDbNow();
        LocalDateTime effectiveFrom = version.getEffectiveFrom();
        if (effectiveFrom != null && effectiveFrom.isAfter(now.plusSeconds(EFFECTIVE_TOLERANCE_SECONDS))) {
            return "版本尚未到生效时间 " + effectiveFrom;
        }
        if (version.getEffectiveTo() != null && !version.getEffectiveTo().isAfter(now)) {
            return "版本已过有效期 " + version.getEffectiveTo();
        }
        return null;
    }

    /**
     * 清掉本版本在向量库里已经没有对应块的向量。
     *
     * <p>重切变短时 {@code persistChunks} 会删掉尾部块，但它们的向量还留在 PG 里：
     * 检索靠回源（{@code chunkId} 查不到正文就跳过）不会返回它们，所以不影响正确性，
     * 却会持续占用空间、拖慢 top-k 扫描。清理失败只告警——索引本身已经成功，
     * 孤儿向量属于存储噪声而不是数据错误。</p>
     *
     * @param docId      文档 ID
     * @param docVersion 版本号
     */
    private void cleanupOrphans(long docId, int docVersion) {
        try {
            List<Long> activeIds = chunkMapper.selectActiveIds(docId, docVersion);
            int deleted = vectorStore.deleteByDocVersionExcept(
                    docId, docVersion, embeddingClient.model(), activeIds);
            if (deleted > 0) {
                LOG.info("清理重切后的孤儿向量 docId={} version={} 删除={} 保留={}",
                        docId, docVersion, deleted, activeIds.size());
            }
        } catch (RuntimeException e) {
            LOG.warn("孤儿向量清理失败 docId={} version={}（不影响检索，下次重索引会再试）", docId, docVersion, e);
        }
    }

    private void safeDelete(long docId, int docVersion) {
        try {
            // 只清这一版：同文档的其它 PUBLISHED 版本可能还在有效期窗口内服务
            vectorStore.deleteByDocVersion(docId, docVersion);
            chunkMapper.deleteFromIndex(docId, docVersion, 0);
            LOG.warn("已清空过期版本的向量与分块 docId={} version={}", docId, docVersion);
        } catch (RuntimeException e) {
            LOG.error("清场失败 docId={} version={}（下次补扫会再试）", docId, docVersion, e);
        }
    }

    private KbIndexResult fail(KbIndexTask task, KbIndexFailure failure, String message, long start) {
        String msg = message == null ? failure.code() : message;
        if (failure.retryable()) {
            taskMapper.requeueOrFail(task.getId(), failure.code(), truncate(msg));
        } else {
            taskMapper.finishFailed(task.getId(), failure.code(), truncate(msg));
        }
        LOG.warn("索引任务失败 taskId={} docId={} version={} code={} retryable={} 耗时={}ms msg={}",
                task.getId(), task.getDocId(), task.getDocVersion(), failure.code(),
                failure.retryable(), elapsed(start), msg);
        return KbIndexResult.failed(task.getId(), task.getDocId(), task.getDocVersion(),
                failure, msg, elapsed(start));
    }

    private KbIndexResult cancel(KbIndexTask task, String reason, long start) {
        taskMapper.cancel(task.getId(), KbIndexFailure.STATE_CHANGED.code(), truncate(reason));
        LOG.info("索引任务取消 taskId={} docId={} version={} 原因={}",
                task.getId(), task.getDocId(), task.getDocVersion(), reason);
        return KbIndexResult.cancelled(task.getId(), task.getDocId(), task.getDocVersion(),
                reason, elapsed(start));
    }

    /** embedding 的分类已经带 {@code EMBED_} 前缀与可重试性，这里翻译成管道枚举只为统一日志口径。 */
    private KbIndexFailure embeddingFailure(EmbeddingFailure failure) {
        return switch (failure) {
            case TIMEOUT, NETWORK, RATE_LIMIT -> KbIndexFailure.PG_DOWN;
            case DIMENSION -> KbIndexFailure.PG_WRITE_FAILED;
            default -> KbIndexFailure.INTERNAL;
        };
    }

    private String leaseOwner() {
        return "kb-index-" + ProcessHandle.current().pid();
    }

    private static long elapsed(long start) {
        return System.currentTimeMillis() - start;
    }

    private static String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() <= 500 ? text : text.substring(0, 497) + "...";
    }

    private static String rootMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return message == null || message.isBlank() ? cursor.getClass().getSimpleName() : message;
    }
}

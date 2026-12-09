package com.threadfit.glucopilot.ai.business.kb.vector;

import java.util.Collection;
import java.util.List;

/**
 * 向量索引的读写口。两种实现：{@code PgVectorStore}（pgvector，生产）与
 * {@code InMemoryVectorStore}（进程内暴力余弦，单测/无 PG 环境）。
 *
 * <h2>这份接口刻意很小</h2>
 * 只有"写一批 / 按文档删 / 检索 / 是否可用"四组动作。没有 list、没有分页、没有统计——
 * 向量索引不是给人看的表，任何"查一下里面有什么"的诉求都该去 MySQL 查 {@code kb_chunk}。
 * 接口越小，两种实现的语义越容易保持一致。
 *
 * <h2>失败语义：宁可"查不到"</h2>
 * {@link #search} 在向量库不可用或出错时返回<b>空列表</b>而不是抛异常：调用方（检索服务）
 * 本来就要处理"没命中"，让它同时处理异常只会增加一条更危险的分支——用模型内部知识补答。
 * 唯一例外是<b>维度不匹配</b>：那是配置错误，必须立刻炸出来，否则会静默检索不到任何东西。
 */
public interface KbVectorStore {

    /**
     * 向量库当前是否可用。实现可以缓存探测结果（例如 30 秒），避免每条检索都打一次连接。
     */
    boolean available();

    /**
     * 批量写入（同一 {@code embedModel} 下按 {@code chunkId} 覆盖）。
     *
     * @param embedModel 这批向量由哪个模型生成
     * @param rows       待写入记录，空集合直接返回
     */
    void upsertAll(String embedModel, List<KbVector> rows);

    /**
     * 删掉某个文档的全部向量（文档下架/归档时调用）。
     *
     * @return 实际删除条数
     */
    int deleteByDoc(long docId);

    /**
     * 删掉某个版本的<b>全部</b>向量（版本下架、或索引过程中发现版本已失效时的清场）。
     *
     * <p>按 {@code (docId, docVersion)} 精确删除：同一文档可能同时存在多个 PUBLISHED 版本
     * （靠有效期窗口区分），按文档删会把仍在服务的那一版一起清空。</p>
     *
     * @param docId      文档 ID（{@code kb_doc.id}）
     * @param docVersion 版本号（{@code kb_doc_version.doc_version}）
     * @return 实际删除条数
     */
    int deleteByDocVersion(long docId, int docVersion);

    /**
     * 删掉某个版本里<b>不在</b> {@code keepChunkIds} 中的向量（重切后尾部块消失时的孤儿清理）。
     *
     * <p>三个条件缺一不可：同一文档的其它版本、同一块的其它模型，都不属于"这条索引的残留"。
     * {@code keepChunkIds} 为空等价于只删这一版、这一模型的向量。</p>
     *
     * @param docId        文档 ID（{@code kb_doc.id}）
     * @param docVersion   版本号（{@code kb_doc_version.doc_version}）
     * @param embedModel   向量模型标识（只清这个模型的向量）
     * @param keepChunkIds 需要保留的块 ID（重切后仍然存在的块）
     * @return 实际删除条数
     */
    int deleteByDocVersionExcept(long docId, int docVersion, String embedModel, Collection<Long> keepChunkIds);

    /**
     * 向量检索，按余弦相似度从高到低返回，最多 {@code query.limit()} 条。
     *
     * <p>只做"按向量找 chunk_id"这一件事：不做阈值过滤、不做同文档去重、不做重排——
     * 那些是检索服务的事，放在这里会让两种实现的差异无限膨胀。</p>
     */
    List<KbVectorHit> search(KbVectorQuery query);
}

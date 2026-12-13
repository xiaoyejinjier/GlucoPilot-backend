package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbChunk;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Collection;
import java.util.List;

/**
 * 分块表（{@code kb_chunk}）的写入与向量状态推进。
 *
 * <h2>{@code content_hash} 是增量复用的键</h2>
 * 重解析同一份文档时，{@code chunk_index} 相同且 {@code content_hash} 相同的块<b>原地保留</b>
 * （id 不变、{@code vector_state=READY} 不变），所以向量不用重算、已有引用也不会断。
 * 只有 hash 变了的块才回落 {@code PENDING} 重算——1e3 块里改一段，实际只重算 1~2 块。
 *
 * <h2>为什么 update 时要把 {@code embed_model} 清空</h2>
 * 正文变了，旧模型产出的向量就作废。留着 {@code embed_model} 会让排查时误以为"这块已经按
 * text-embedding-v3 算过"，而实际上它对应的是上一版正文。
 */
@Mapper
    /**
     * <p>{@code kb_chunk} 的数据访问：按版本取块、词法检索、取正文、向量状态流转、计数。</p>
     * <p>词法检索走 {@code FULLTEXT ... WITH PARSER ngram}（中文按 2 字切分），
     * 只返回 chunkId 与分数，正文由 {@code selectContentsByIds} 二次取回——
     * 这样"排序"与"取正文"可以分开优化，也避免大字段参与排序。</p>
     */
public interface KbChunkMapper extends BaseMapper<KbChunk> {

    /** 某文档某版本的全部分块（含 SUPERSEDED，重切时按 index 对齐用）。 */
    @Select("SELECT id, doc_id, doc_version, chunk_index, heading_path, content, content_hash, token_estimate, "
            + "edited, char_count, strategy, block_from, block_to, page_from, page_to, chunk_state, vector_state, "
            + "embed_model, gmt_create, gmt_modified FROM kb_chunk "
            + "WHERE doc_id = #{docId} AND doc_version = #{docVersion} ORDER BY chunk_index ASC")
    List<KbChunk> selectByDocVersion(@Param("docId") long docId, @Param("docVersion") int docVersion);

    /**
     * 一批文档的 READY 块（标注工作台的候选项）。
     *
     * <p>只取 {@code vector_state = READY}：还没算向量的块不会被检索命中，把它们列成候选只会
     * 让人标了却永远命不中。
     *
     * @param docIds 文档 ID 集合
     * @return 块列表（按文档、块序号排序）；没有则空列表
     */
    @Select("<script>SELECT id, doc_id, doc_version, chunk_index, heading_path, content, char_count, "
            + "chunk_state, vector_state FROM kb_chunk WHERE chunk_state = 'ACTIVE' AND vector_state = 'READY' "
            + "AND doc_id IN <foreach collection='docIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + " ORDER BY doc_id, chunk_index</script>")
    List<KbChunk> selectReadyByDocIds(@Param("docIds") Collection<Long> docIds);
    /** 正文变了：覆盖内容并回落 {@code PENDING}（id 不变，引用与面包屑都不破）。 */
    @Update("UPDATE kb_chunk SET chunk_index = #{chunk.chunkIndex}, heading_path = #{chunk.headingPath}, "
            + "content = #{chunk.content}, content_hash = #{chunk.contentHash}, token_estimate = #{chunk.tokenEstimate}, "
            + "char_count = #{chunk.charCount}, strategy = #{chunk.strategy}, block_from = #{chunk.blockFrom}, "
            + "block_to = #{chunk.blockTo}, page_from = #{chunk.pageFrom}, page_to = #{chunk.pageTo}, "
            + "chunk_state = 'ACTIVE', vector_state = 'PENDING', embed_model = NULL, edited = 0 "
            + "WHERE id = #{chunk.id}")
    int updateContent(@Param("chunk") KbChunk chunk);

    /** 重切后变短的尾部块：同一版本内已不存在，物理删除（新正文里没有它们了）。 */
    @Delete("DELETE FROM kb_chunk WHERE doc_id = #{docId} AND doc_version = #{docVersion} "
            + "AND chunk_index >= #{fromIndex}")
    int deleteFromIndex(@Param("docId") long docId,
                        @Param("docVersion") int docVersion,
                        @Param("fromIndex") int fromIndex);

    /**
     * 本版本仍然存在的块 ID（按 {@code chunk_index} 升序）。
     *
     * <p>重切变短时 {@code deleteFromIndex} 会物理删掉尾部块，它们在向量库里没有对应正文了；
     * 管道拿这份清单去清孤儿向量，避免 PG 越积越多。</p>
     *
     * @param docId      文档 ID（{@code kb_doc.id}）
     * @param docVersion 版本号（{@code kb_doc_version.doc_version}）
     * @return 存活的块 ID；没有则空列表
     */
    @Select("SELECT id FROM kb_chunk WHERE doc_id = #{docId} AND doc_version = #{docVersion} "
            + "AND chunk_state = 'ACTIVE' ORDER BY chunk_index")
    List<Long> selectActiveIds(@Param("docId") long docId, @Param("docVersion") int docVersion);
    /** 待算向量的块（按批取）；{@code FAILED} 不参与——它们要人看，不该被重试反复烧钱。 */
    @Select("SELECT id, doc_id, doc_version, chunk_index, heading_path, content, content_hash, token_estimate, "
            + "edited, char_count, strategy, block_from, block_to, page_from, page_to, chunk_state, vector_state, "
            + "embed_model FROM kb_chunk WHERE doc_id = #{docId} AND doc_version = #{docVersion} "
            + "AND chunk_state = 'ACTIVE' AND vector_state = 'PENDING' ORDER BY chunk_index ASC LIMIT #{limit}")
    List<KbChunk> selectPendingVectors(@Param("docId") long docId,
                                       @Param("docVersion") int docVersion,
                                       @Param("limit") int limit);

    /**
     * 标记向量已进 PG。
     *
     * <p>{@code AND vector_state = 'PENDING'} 让这条语句幂等，也顺带成了一个断言：
     * 影响行数比预期少，说明"MySQL 说 PENDING 但 PG 早有"或"这一块被别的实例抢先标了"，
     * 两种情况都值得在日志里留一笔。
     */
    @Update("<script>UPDATE kb_chunk SET vector_state = 'READY', embed_model = #{embedModel} "
            + "WHERE vector_state = 'PENDING' AND id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int markReady(@Param("ids") Collection<Long> ids, @Param("embedModel") String embedModel);

    /** 单块永久失败（典型：超模型上下文长度）。留痕供人看，不参与重试。 */
    @Update("UPDATE kb_chunk SET vector_state = 'FAILED', embed_model = NULL WHERE id = #{id}")
    int markFailed(@Param("id") long id);

    /** 某文档某版本的块数（回写 {@code kb_doc_version.chunk_count} 的真相来源）。 */
    @Select("SELECT COUNT(*) FROM kb_chunk WHERE doc_id = #{docId} AND doc_version = #{docVersion} "
            + "AND chunk_state = 'ACTIVE'")
    int countActive(@Param("docId") long docId, @Param("docVersion") int docVersion);

    /** 待办块数（补扫/后台"索引缺失"列用）：只数 PENDING，FAILED 单独看。 */
    @Select("SELECT COUNT(*) FROM kb_chunk WHERE doc_id = #{docId} AND doc_version = #{docVersion} "
            + "AND chunk_state = 'ACTIVE' AND vector_state = 'PENDING'")
    int countPendingVectors(@Param("docId") long docId, @Param("docVersion") int docVersion);

    /** 已就绪块数（后台列表「已索引块数」）。 */
    @Select("SELECT COUNT(*) FROM kb_chunk WHERE doc_id = #{docId} AND doc_version = #{docVersion} "
            + "AND chunk_state = 'ACTIVE' AND vector_state = 'READY'")
    int countReady(@Param("docId") long docId, @Param("docVersion") int docVersion);

    /**
     * 词法召回（{@code ngram} 全文索引）。
     *
     * <p>只返回分数与定位，不返回正文：融合排序只需要 id 与名次，正文按最终选中的几条再取一次，
     * 免得把 20 条候选的几百字都拉进堆内存。
     *
     * <p>{@code MATCH ... AGAINST} 走的是 {@code ft_kbc_content}（`WITH PARSER ngram`），所以中文
     * 不需要分词服务；但分数会随语料规模整体缩放（实测 2 块语料时分数是 5.7e-9），
     * 因此调用方<b>只能用名次，不能拿分数当阈值</b>。
     */
    /**
     * 全库已就绪的向量块数。
     *
     * <p>评测批次要记这个数：两轮指标不同时，先看是不是"库里的东西变了"，
     * 否则会把"文档多了"误读成"检索变差了"。
     */
    @Select("SELECT COUNT(*) FROM kb_chunk WHERE vector_state = 'READY'")
    int countReadyAll();
    @Select("SELECT id AS chunkId, doc_id AS docId, doc_version AS docVersion, "
            + "MATCH(content) AGAINST(#{query}) AS score FROM kb_chunk "
            + "WHERE chunk_state = 'ACTIVE' "
            + "AND MATCH(content) AGAINST(#{query}) "
            + "ORDER BY score DESC, id ASC LIMIT #{limit}")
    List<KbChunkLexicalRow> searchLexical(@Param("query") String query, @Param("limit") int limit);

    /**
     * 按 id 批量取正文（融合后的最终候选）。
     *
     * <p>没有 {@code is_deleted}：这张表的下线语义是 {@code chunk_state=SUPERSEDED}，
     * 由重切与下架维护，不是逻辑删除。
     */
    @Select("<script>SELECT id, doc_id, doc_version, chunk_index, heading_path, content, token_estimate, "
            + "char_count, strategy, chunk_state, vector_state, embed_model FROM kb_chunk WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<KbChunk> selectContentsByIds(@Param("ids") Collection<Long> ids);
}

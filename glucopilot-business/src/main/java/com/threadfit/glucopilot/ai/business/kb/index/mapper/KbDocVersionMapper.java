package com.threadfit.glucopilot.ai.business.kb.index.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.index.entity.KbDocVersion;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 版本行的读与「索引完成后回写计数」（{@code kb_doc_version}）。
 *
 * <p>管道对这张表只做两件事：开工前读状态（能不能索引、解析稿还是不是那一版）、收尾时写回
 * {@code chunk_count/token_count}。审核流转（提交/通过/驳回/下架）属于管理端状态机，
 * 不在这条链路里——管道发现状态不对只会取消自己，不会替运营改状态。
 */
@Mapper
public interface KbDocVersionMapper extends BaseMapper<KbDocVersion> {

    /**
     * 按 (docId, docVersion) 取一行。
     *
     * <p>用一条查询取回全部需要的字段（状态 + 有效期 + 解析修订号 + 原文位置），
     * 步⑤ 的回源校验也复用它——每批一次主键级查询（&lt;1ms），换的是"下架必定生效"。
     */
    @Select("SELECT id, doc_id, doc_version, source_type, storage_key, file_type, content_hash, "
            + "chunk_count, token_count, review_state, effective_from, effective_to, parsed_revision, gmt_create "
            + "FROM kb_doc_version WHERE doc_id = #{docId} AND doc_version = #{docVersion}")
    KbDocVersion selectByDocAndVersion(@Param("docId") long docId, @Param("docVersion") int docVersion);

    /** 索引完成后回写块数与 token 合计（版本详情页与后台列表都读这两列）。 */
    @Update("UPDATE kb_doc_version SET chunk_count = #{chunkCount}, token_count = #{tokenCount} "
            + "WHERE id = #{id}")
    int updateCounts(@Param("id") long id,
                     @Param("chunkCount") int chunkCount,
                     @Param("tokenCount") int tokenCount);

    /**
     * 文档类别（MEDICAL / PRODUCT）——PG 侧 {@code kb_chunk_vec.category} 的 CHECK 只认这两个值。
     *
     * <p>为什么放在这个 Mapper 而不是单开 {@code KbDocMapper}：本仓库的
     * {@code PersistenceConfiguration.BusinessMappers} 只收 {@code BaseMapper} 子接口，
     * 一个只带 {@code @Select} 的裸 Mapper 不会被注册（踩过：调它就报 Invalid bound statement）。
     * 为一列 category 引入 {@code KbDoc} 实体 + 完整 Mapper 不值得，版本行的读写方在这里，
     * 顺带取一次类别最省。
     */
    @Select("SELECT category FROM kb_doc WHERE id = #{docId}")
    String selectCategory(@Param("docId") long docId);
}

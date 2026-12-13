package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDoc;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 文档身份（{@code kb_doc}）的读写。
 *
 * <p>只有登记与软删除走这里；筛选/分页用 MyBatis-Plus 的 {@code QueryWrapper} 在服务层拼，
 * 因为条件是运营现场组合出来的（类目 × 风险级 × 状态 × 关键词），写死成注解 SQL 只会更难读。
 *
 * <p>{@code @TableLogic} 自动追加 {@code is_deleted = 0}，所以这里的四个自定义查询都不要再写删除条件。
 */
@Mapper
    /**
     * <p>{@code kb_doc} 的数据访问：编码查重（含已删除行）、取类目/风险、按编码批量查、
     * 以及"释放编码并置删除位"那一条 UPDATE。</p>
     */
public interface KbDocMapper extends BaseMapper<KbDoc> {

    /** 文档编码是否已被占用（含已删除行：唯一键含 is_deleted，删掉的编码仍是"占着"的）。 */
    @Select("SELECT COUNT(*) FROM kb_doc WHERE doc_code = #{docCode}")
    int countByDocCodeIncludeDeleted(@Param("docCode") String docCode);

    /** 取类别（MEDICAL / PRODUCT）：审阅规则与 PG 侧 CHECK 都按它分流。 */
    @Select("SELECT category FROM kb_doc WHERE id = #{docId}")
    String selectCategoryById(@Param("docId") long docId);

    /** 取风险级别（L1/L2/L3）：块级编辑能改什么由它决定。 */
    @Select("SELECT risk_level FROM kb_doc WHERE id = #{docId}")
    String selectRiskLevelById(@Param("docId") long docId);

    /**
     * 按编码批量取 id（评测用例的白名单存的是 doc_code，跑的时候要换成 id 才能比对命中）。
     *
     * <p>手写 SQL 而不是在服务层拼 {@code LambdaQueryWrapper}：评测与切片都在纯函数层里被单测覆盖，
     * 一旦服务层用上 lambda wrapper，凡是不带 Spring/MyBatis 初始化的单测都会因为
     * "can not find lambda cache for this entity" 而炸——读路径写死 SQL 反而更好测。
     */
    @Select("<script>SELECT id, doc_code FROM kb_doc WHERE is_deleted = 0 AND doc_code IN "
            + "<foreach collection='codes' item='code' open='(' separator=',' close=')'>#{code}</foreach>"
            + "</script>")
    List<KbDoc> selectByCodes(@Param("codes") List<String> codes);

    /**
     * 改受众（USER / DOCTOR / BOTH）。
     *
     * <p>刻意不用 {@code BaseMapper.updateById}：那会把整行覆盖一遍，
     * 一旦有别的请求同时改了标题，后到的这次就把别人的改动冲掉了。
     * 这里只写一列，影响行数还能用来判断"文档是否还在"。</p>
     *
     * <p>改这一列**不需要重建索引**：受众不进向量库，过滤发生在检索回源那条 SQL 上。</p>
     */
    @Update("UPDATE kb_doc SET audience = #{audience}, updated_by = #{updatedBy}, gmt_modified = #{now} "
            + "WHERE id = #{docId} AND is_deleted = 0")
    int updateAudience(@Param("docId") long docId, @Param("audience") String audience,
                       @Param("updatedBy") Long updatedBy, @Param("now") LocalDateTime now);

    /**
     * 删除草稿前把编码改名，释放唯一键。
     *
     * <p>唯一键 {@code uk_kbd_code(doc_code, is_deleted)} 把删除标记也算进去了，所以同一个编码删两次
     * （先删 A、新建同编码 B、再删 B）会撞键。删除时把编码改成 {@code 原编码#文档ID}：
     * 既释放了编码可以重新使用，又让删除行仍能人工追溯是哪一份。</p>
     */
    @Update("UPDATE kb_doc SET doc_code = #{docCode}, updated_by = #{updatedBy}, gmt_modified = #{now} "
            + "WHERE id = #{docId} AND is_deleted = 0")
    int updateDocCode(@Param("docId") long docId, @Param("docCode") String docCode,
                      @Param("updatedBy") Long updatedBy, @Param("now") LocalDateTime now);

    /**
     * 释放编码 + 软删除，**一条语句完成**。
     *
     * <p>为什么不能拆成两步：两步之间失败会留下「编码已经改名、行却还活着」的半成品——文档还在列表里，
     * 但编码被改成了 {@code 原编码#id}，运营既删不掉也建不回来。一条 UPDATE 天然原子。</p>
     *
     * <p>三个删除列必须一起写：{@code chk_kbd_del_consistent} 要求
     * {@code is_deleted = 1} 时 {@code deleted_by} / {@code deleted_at} 都非空；
     * MyBatis-Plus 的 {@code deleteById} 只写 {@code is_deleted}，会直接撞这个约束。</p>
     */
    @Update("UPDATE kb_doc SET doc_code = #{docCode}, is_deleted = 1, deleted_by = #{deletedBy}, "
            + "deleted_at = #{now}, updated_by = #{deletedBy}, gmt_modified = #{now} "
            + "WHERE id = #{docId} AND is_deleted = 0")
    int releaseCodeAndDelete(@Param("docId") long docId, @Param("docCode") String docCode,
                             @Param("deletedBy") Long deletedBy, @Param("now") LocalDateTime now);

    /**
     * 语料覆盖：受众 × 类别的已发布文档数与块数（评测覆盖矩阵用）。
     *
     * <p>只统计 {@code review_state = 'PUBLISHED'} 的版本：草稿与待审版本不进索引，
     * 把它们算进「库内块数」会让覆盖矩阵虚高。同一文档若存在多个已发布版本（历史遗留），
     * 文档数用 {@code DISTINCT} 去重、块数取和，宁可偏高也不漏掉。</p>
     *
     * @return 每个（受众, 类别）组合一行
     */
    @Select("SELECT d.audience, d.category, COUNT(DISTINCT d.id) AS docs, SUM(v.chunk_count) AS chunks"
            + " FROM kb_doc d JOIN kb_doc_version v ON v.doc_id = d.id AND v.review_state = 'PUBLISHED'"
            + " WHERE d.is_deleted = 0 GROUP BY d.audience, d.category ORDER BY d.audience, d.category")
    List<com.threadfit.glucopilot.ai.business.kb.eval.data.po.KbEvalCorpusStat> selectCorpusStats();
}

package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDoc;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 文档身份（{@code kb_doc}）的读写。
 *
 * <p>只有登记与软删除走这里；筛选/分页用 MyBatis-Plus 的 {@code QueryWrapper} 在服务层拼，
 * 因为条件是运营现场组合出来的（类目 × 风险级 × 状态 × 关键词），写死成注解 SQL 只会更难读。
 *
 * <p>{@code @TableLogic} 自动追加 {@code is_deleted = 0}，所以这里的四个自定义查询都不要再写删除条件。
 */
@Mapper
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
}

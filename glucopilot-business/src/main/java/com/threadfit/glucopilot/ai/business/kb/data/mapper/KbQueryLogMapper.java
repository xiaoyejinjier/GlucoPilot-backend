package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbQueryLog;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

/**
 * 知识库检索审计的读写（{@code kb_query_log}）。
 *
 * <p>写入只有 {@link BaseMapper#insert}，没有 update —— 账本只追加；唯一的删除途径是保留期清理。
 */
public interface KbQueryLogMapper extends BaseMapper<KbQueryLog> {

    /**
     * 按保留期分批删除。
     *
     * <p>{@code LIMIT} 让每次删除有界：一次删几十万行会长时间持锁、撑大 undo，
     * 而审计是低价值数据，慢一点删没有代价。
     */
    @Delete("DELETE FROM kb_query_log WHERE gmt_create < #{before} LIMIT #{batch}")
    int deleteOlderThan(@Param("before") LocalDateTime before, @Param("batch") int batch);

    /**
     * 管理端列表：按 id 倒序，可按用户与是否命中过滤。
     *
     * <p>不返回 JSON 列的原文片段——列表只要元数据，正文本来也不在这张表里。
     */
    @Select("<script>SELECT * FROM kb_query_log WHERE 1 = 1 "
            + "<if test='userId != null'>AND user_id = #{userId} </if>"
            + "<if test='hit != null'>AND hit = #{hit} </if>"
            + "ORDER BY id DESC</script>")
    IPage<KbQueryLog> selectAuditPage(IPage<KbQueryLog> page,
                                     @Param("userId") Long userId,
                                     @Param("hit") Integer hit);
}

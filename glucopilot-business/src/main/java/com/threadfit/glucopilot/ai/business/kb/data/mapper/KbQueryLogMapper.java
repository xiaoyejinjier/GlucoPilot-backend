package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbQueryLog;
import com.threadfit.glucopilot.ai.business.kb.query.dto.KbPassageShardRow;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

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
     * 取某一轮注入的知识库片段（给 {@code chat_context} 的 kb_passage 分片用）。
     *
     * <p>按 {@code user_id + message_id} 双条件定位：只用 message_id 也够，但多一个条件
     * 就能保证「分片挂在谁的对话上」与检索记录一致——这条链路在异步回调线程里跑，
     * 拿到的 userId 万一错位，双条件会把错行挡住而不是写进别人名下。
     *
     * <p>按 id 升序返回：同一轮里先查的排在前面，与「上下文构成」的展示顺序一致。
     * 一次用户消息理论上只会触发一次检索（工具回环里重复调用由 {@code ToolRepeatGuard} 挡），
     * {@code limit} 只是防御性上限。
     */
    @Select("SELECT id, injected_tokens AS injectedTokens FROM kb_query_log "
            + "WHERE user_id = #{userId} AND message_id = #{messageId} "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<KbPassageShardRow> selectPassageShards(@Param("userId") Long userId,
                                                @Param("messageId") Long messageId,
                                                @Param("limit") int limit);

    /**
     * 本会话最近一次检索最终给模型的块 id 列表（JSON 数组）。
     *
     * <p>只取 {@code selected_ids}：那是模型真正看过的东西，也是 {@code get_kb_evidence}
     * 允许展开的集合（T4）。按 id 倒序取一行——不看时间列，避免数据库时钟与应用时钟不一致时
     * 把"刚刚那次"排除掉（这张表的 id 严格递增）。
     *
     * <p>按 {@code user_id + session_id} 双条件：会话 id 理论上已唯一，但多带一个条件
     * 能让"拿别人会话的 id"这种越权直接返回空，而不是返回别人的引用集合。
     */
    @Select("SELECT selected_ids FROM kb_query_log "
            + "WHERE user_id = #{userId} AND session_id = #{sessionId} AND selected_ids IS NOT NULL "
            + "ORDER BY id DESC LIMIT 1")
    String selectLatestSelectedIds(@Param("userId") Long userId, @Param("sessionId") Long sessionId);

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

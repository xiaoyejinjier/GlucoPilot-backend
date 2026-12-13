package com.threadfit.glucopilot.ai.business.kb.eval.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalCaseChunk;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/**
 * 块级标注读写（{@code kb_eval_case_chunk}）。
 *
 * <p>读取一律按批（一次取回整批用例的标注），因为一轮评测要在内存里逐题比对 top5 的 {@code chunk_id}，
 * 一题一次查询会变成几百次往返。写入按"整题替换"（先删后插）：标注是人对一道题的一次性判断，
 * 增量合并会留下"他改主意了但旧标还在"的叠加态。
 */
@Mapper
public interface KbEvalCaseChunkMapper extends BaseMapper<KbEvalCaseChunk> {

    /**
     * 一批用例的全部标注（评测时一次取回）。
     *
     * @param caseIds 用例 ID 集合；调用方保证非空
     * @return 标注行；没有则空列表
     */
    @Select("<script>SELECT id, case_id, chunk_id, doc_id, doc_version, chunk_index, grade, note, "
            + "labeled_by, labeled_at, gmt_create FROM kb_eval_case_chunk WHERE case_id IN "
            + "<foreach collection='caseIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + " ORDER BY case_id, grade DESC</script>")
    List<KbEvalCaseChunk> selectByCaseIds(@Param("caseIds") Collection<Long> caseIds);

    /**
     * 单题的全部标注。
     *
     * @param caseId 用例 ID
     * @return 标注行（grade 降序）
     */
    @Select("SELECT id, case_id, chunk_id, doc_id, doc_version, chunk_index, grade, note, "
            + "labeled_by, labeled_at, gmt_create FROM kb_eval_case_chunk WHERE case_id = #{caseId} "
            + "ORDER BY grade DESC, chunk_index ASC")
    List<KbEvalCaseChunk> selectByCaseId(@Param("caseId") Long caseId);

    /**
     * 清掉一题的标注（整题替换的前半步）。
     *
     * @param caseId 用例 ID
     * @return 删除行数
     */
    @Delete("DELETE FROM kb_eval_case_chunk WHERE case_id = #{caseId}")
    int deleteByCaseId(@Param("caseId") Long caseId);

    /**
     * 标注总量与已标注题数（进度条用）。
     *
     * @return 一行两列：{@code labels}、{@code cases}
     */
    @Select("SELECT COUNT(*) AS labels, COUNT(DISTINCT case_id) AS cases FROM kb_eval_case_chunk")
    java.util.Map<String, Object> selectProgress();

    /**
     * 过期标注数：{@code chunk_id} 在 {@code kb_chunk} 里已经不存在（重新切块后旧块被物理删除）。
     *
     * <p>过期标注必须显式暴露：它们不会报错，只会让某道题的 chunk_recall 永久为 0，
     * 看起来像"检索退步了"。
     *
     * @return 过期行数
     */
    @Select("SELECT COUNT(*) FROM kb_eval_case_chunk l LEFT JOIN kb_chunk c ON c.id = l.chunk_id "
            + "WHERE c.id IS NULL")
    int countStale();
}

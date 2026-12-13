package com.threadfit.glucopilot.ai.business.kb.eval.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalResult;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 评测结果读取（{@code kb_eval_result}）。
 */
@Mapper
    /**
     * <p>{@code kb_eval_result} 的数据访问：按运行取逐题结果。</p>
     */
public interface KbEvalResultMapper extends BaseMapper<KbEvalResult> {

    @Select("SELECT id, run_id, case_id, hit, hit_rank, top_ids, answer,"
            + " verdict, judge_reason, judge_model, judge_prompt_ver, judged_at,"
            + " judged_by, score, chunk_hit, chunk_precision, ndcg5, chunk_labels, note, gmt_create"
            + " FROM kb_eval_result WHERE run_id = #{runId} ORDER BY case_id")
    List<KbEvalResult> selectByRun(long runId);
}

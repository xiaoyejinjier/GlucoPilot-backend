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
public interface KbEvalResultMapper extends BaseMapper<KbEvalResult> {

    @Select("SELECT id, run_id, case_id, hit, hit_rank, top_ids, answer, judged_by, score, note, gmt_create"
            + " FROM kb_eval_result WHERE run_id = #{runId} ORDER BY case_id")
    List<KbEvalResult> selectByRun(long runId);
}

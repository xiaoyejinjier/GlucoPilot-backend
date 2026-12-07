package com.threadfit.glucopilot.ai.business.kb.eval.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalCase;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 评测用例读取（{@code kb_eval_case}）。
 *
 * <p>一次全量取回启用用例（几十条），不按分页跑：一轮评测要的是<b>同一套全量用例</b>，
 * 分页会把两轮的数字变成"不同的分母"，没法比。
 */
@Mapper
public interface KbEvalCaseMapper extends BaseMapper<KbEvalCase> {

    @Select("SELECT id, case_code, category, question, expected_points, allowed_doc_ids, must_not_claim,"
            + " difficulty, is_enabled, remark, created_by"
            + " FROM kb_eval_case WHERE is_enabled = 1 ORDER BY case_code")
    List<KbEvalCase> selectEnabled();
}

package com.threadfit.glucopilot.ai.business.kb.eval.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalRun;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 评测批次读取（{@code kb_eval_run}）。
 */
@Mapper
    /**
     * <p>{@code kb_eval_run} 的数据访问：取最近的运行记录。</p>
     */
public interface KbEvalRunMapper extends BaseMapper<KbEvalRun> {

    @Select("SELECT id, run_code, embed_model, chunk_config, top_k, rerank_enabled, rerank_candidates,"
            + " chunk_count, case_count, case_set_version, recall5, mrr,"
            + " citation_acc, unsupported, top1_unsupported, status, started_at, finished_at, created_by,"
            + " retrieval_precision, citation_recall, cas_proxy, over_answer_rate, over_refusal_rate,"
            + " answer_mode, chunk_recall5, ndcg5, chunk_precision, labeled_cases, chunk_label_version"
            + " FROM kb_eval_run ORDER BY id DESC LIMIT #{limit}")
    List<KbEvalRun> selectRecent(int limit);
}

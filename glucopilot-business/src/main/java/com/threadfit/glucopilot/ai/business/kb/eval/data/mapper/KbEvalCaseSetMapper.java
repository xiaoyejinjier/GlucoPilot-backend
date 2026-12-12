package com.threadfit.glucopilot.ai.business.kb.eval.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalCaseSet;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 评测用例集版本读写（{@code kb_eval_case_set}）。
 */
@Mapper
public interface KbEvalCaseSetMapper extends BaseMapper<KbEvalCaseSet> {

    /**
     * 取最新登记的版本。
     *
     * <p>用 {@code ORDER BY version DESC LIMIT 1} 而不是 {@code MAX(version)}+回查：
     * 版本号是单调递增的，一次查询就够；空表返回 {@code null}（首次跑批自举用）。
     *
     * @return 最新版本；还没有任何登记时返回 {@code null}
     */
    @Select("SELECT id, version, content_hash, case_count, note, created_by, created_at"
            + " FROM kb_eval_case_set ORDER BY version DESC LIMIT 1")
    KbEvalCaseSet selectLatest();

    /**
     * 最近的若干版本（管理端展示用）。
     *
     * @param limit 返回条数上限
     * @return 版本列表，最新在前
     */
    @Select("SELECT id, version, content_hash, case_count, note, created_by, created_at"
            + " FROM kb_eval_case_set ORDER BY version DESC LIMIT #{limit}")
    List<KbEvalCaseSet> selectRecent(int limit);
}

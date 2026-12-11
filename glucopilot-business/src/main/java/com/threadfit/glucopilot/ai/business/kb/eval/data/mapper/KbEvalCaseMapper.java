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
    /**
     * <p>{@code kb_eval_case} 的数据访问：取全部启用的用例（按难度、编码排序，保证多次运行顺序一致）。</p>
     */
public interface KbEvalCaseMapper extends BaseMapper<KbEvalCase> {

    /**
     * <p>{@code kb_eval_case} 的数据访问：取全部启用的用例（按编码排序，保证多次运行顺序一致）。</p>
     *
     * <p>列清单用 {@code *}：V145 加过 {@code acceptable_doc_ids}/{@code answerable} 等列，
     * 当时这里还是手写列清单，结果迁移改了表、查询没跟着改，标注在库里生效了但评测读不到
     * （表现为「扩集后精确率一点没变」）。用 {@code *} 免得下次加列再踩一遍。</p>
     */
    @Select("SELECT * FROM kb_eval_case WHERE is_enabled = 1 ORDER BY case_code")
    List<KbEvalCase> selectEnabled();
}

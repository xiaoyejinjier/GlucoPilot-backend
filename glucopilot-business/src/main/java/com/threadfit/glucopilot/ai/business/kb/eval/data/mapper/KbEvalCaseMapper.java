package com.threadfit.glucopilot.ai.business.kb.eval.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.eval.data.entity.KbEvalCase;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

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

    /**
     * 按编码取一条用例（标注工作台用）。
     *
     * @param caseCode 用例编码
     * @return 用例；不存在返回 {@code null}
     */
    @Select("SELECT * FROM kb_eval_case WHERE case_code = #{caseCode}")
    KbEvalCase selectByCode(@Param("caseCode") String caseCode);

    /**
     * 块级标注版本 +1。
     *
     * <p>标注改了就必须让题库指纹变（{@code caseFingerprint} 里含这一列），
     * 否则「chunk_recall 掉了」分不清是检索退步还是标准变严。
     *
     * @param caseId 用例 ID
     * @return 更新行数
     */
    @Update("UPDATE kb_eval_case SET chunk_label_version = chunk_label_version + 1 WHERE id = #{caseId}")
    int bumpChunkLabelVersion(@Param("caseId") Long caseId);

    /**
     * 按类别聚合启用用例：总数、难度分布、负样本数（覆盖矩阵用）。
     *
     * <p>{@code SUM(difficulty = 1)} 这类写法依赖 MySQL 把布尔表达式当 0/1，可读性比三条
     * {@code COUNT(CASE WHEN ...)} 好，且一次扫描只算一遍。</p>
     *
     * @return 每个类别一行
     */
    @Select("SELECT category, COUNT(*) AS total,"
            + " SUM(difficulty = 1) AS difficult1,"
            + " SUM(difficulty = 2) AS difficult2,"
            + " SUM(difficulty = 3) AS difficult3,"
            + " SUM(answerable = 0) AS negatives"
            + " FROM kb_eval_case WHERE is_enabled = 1 GROUP BY category ORDER BY category")
    List<com.threadfit.glucopilot.ai.business.kb.eval.data.po.KbEvalCategoryStat> selectCategoryStats();

    /**
     * 按题型与可否作答聚合（覆盖矩阵用）。
     *
     * @return 每个（题型, 可否作答）组合一行
     */
    @Select("SELECT case_type AS caseType, answerable, COUNT(*) AS total FROM kb_eval_case"
            + " WHERE is_enabled = 1 GROUP BY case_type, answerable ORDER BY case_type, answerable")
    List<com.threadfit.glucopilot.ai.business.kb.eval.data.po.KbEvalTypeStat> selectTypeStats();
}

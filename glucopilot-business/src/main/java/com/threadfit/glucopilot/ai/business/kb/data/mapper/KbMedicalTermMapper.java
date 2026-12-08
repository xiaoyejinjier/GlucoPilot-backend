package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbMedicalTerm;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 医学词表读取（{@code kb_medical_terms}）。
 *
 * <p>一次全量取回（&lt;200 行）在内存里建索引，而不是每改一个块查一次库：
 * 一次块级编辑最多几百个 op，逐个查库会把"改错字"变成一个 N+1 问题。
 */
@Mapper
    /**
     * <p>{@code kb_medical_terms} 的数据访问。只有一个查询：一次取回所有启用的词条。</p>
     */
public interface KbMedicalTermMapper extends BaseMapper<KbMedicalTerm> {

    @Select("SELECT id, term, term_type, note, is_enabled FROM kb_medical_terms WHERE is_enabled = 1")
    List<KbMedicalTerm> selectEnabled();
}

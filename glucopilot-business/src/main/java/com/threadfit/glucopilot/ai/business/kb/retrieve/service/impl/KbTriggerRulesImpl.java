package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbMedicalTerm;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbMedicalTermMapper;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbTriggerRules;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 硬触发规则（T5）：词表命中 + 症状/剂量词正则。
 *
 * <h2>为什么只认 DRUG / METRIC / ACTION 三类词</h2>
 * {@code kb_medical_terms} 里还有 UNIT（mg、mmol/L）。单位几乎出现在任何一句血糖对话里，
 * 拿它当触发条件等于「每轮都查」，反而把前缀缓存与延迟都拖下水。单位只在
 * 「块级编辑的数字+单位锁」里用，不参与触发。
 *
 * <h2>为什么要正则兜底</h2>
 * 词表是收敛的（60 条），而用户表达是发散的：「这药伤肾吗」既没有药名也没有指标名。
 * 症状、剂量、禁忌这些词是「医学问句」的高召回特征，命中就查，不必精确。
 */
@Slf4j
@Service
    /**
     * <p>预检索触发规则：判断"这句话要不要先去查知识库"。</p>
     * <p>判据是医学词表（药名/指标/用药动作）与症状正则，<b>不含单位</b>——
     * "mg" 这种词几乎每句医嘱都会出现，用它触发会让每一轮都去检索。
     * 把"要不要查"从模型手里拿走的理由：模型经常在明显该查的时候不查，而它不查的时候
     * 用户看到的就是凭记忆编的答案。</p>
     */
public class KbTriggerRulesImpl implements KbTriggerRules {

    /** 参与触发的词表类型。 */
    private static final Set<String> TRIGGER_TYPES = Set.of("DRUG", "METRIC", "ACTION");

    /** 最多记几个命中词：日志与提示用，不需要全量。 */
    private static final int MAX_MATCHED = 3;

    /** 医学问句的高召回特征词。刻意保持短小：每加一个都要能被"闲聊"排除。 */
    private static final Pattern TRIGGER_PATTERN = Pattern.compile(
            "血糖|空腹|餐后|饭前|饭后|糖化|低血糖|高血糖|副作用|不良反应|禁忌|剂量|"
                    + "怎么吃|能不能吃|能吃吗|换药|停药|打针|注射|胰岛素|伤肾|伤肝");

    private final KbMedicalTermMapper termMapper;

    /**
     * 构造规则实现。
     * @param termMapper 词表数据源（一次全量载入，两百条以内）
     * @param termMapper 术语 Mapper（取启用中的术语，避免块编辑时的 N+1）
     */
    public KbTriggerRulesImpl(KbMedicalTermMapper termMapper) {
        this.termMapper = termMapper;
    }

    @Override
    /**
     * {@inheritDoc}
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public Trigger decide(String text) {
        if (text == null || text.isBlank()) {
            return Trigger.none();
        }
        boolean patternHit = TRIGGER_PATTERN.matcher(text).find();
        List<String> matched = matchedTerms(text);
        boolean termHit = !matched.isEmpty();
        if (!patternHit && !termHit) {
            return Trigger.none();
        }
        String reason = patternHit && termHit ? "term+pattern" : (termHit ? "term" : "pattern");
        return new Trigger(true, reason, matched);
    }

    private List<String> matchedTerms(String text) {
        List<KbMedicalTerm> terms;
        try {
            terms = termMapper.selectEnabled();
        } catch (RuntimeException e) {
            // 词表读不到不能影响对话：退化成只靠正则
            log.warn("读取医学词表失败，本轮只按正则判定：{}", e.toString());
            return List.of();
        }
        if (terms == null || terms.isEmpty()) {
            return List.of();
        }
        List<String> matched = new ArrayList<>(MAX_MATCHED);
        for (KbMedicalTerm term : terms) {
            if (term.getTerm() == null || term.getTerm().isBlank()) {
                continue;
            }
            String type = term.getTermType() == null ? "" : term.getTermType().toUpperCase();
            if (!TRIGGER_TYPES.contains(type)) {
                continue;
            }
            if (text.contains(term.getTerm())) {
                matched.add(term.getTerm());
                if (matched.size() >= MAX_MATCHED) {
                    break;
                }
            }
        }
        return matched;
    }
}

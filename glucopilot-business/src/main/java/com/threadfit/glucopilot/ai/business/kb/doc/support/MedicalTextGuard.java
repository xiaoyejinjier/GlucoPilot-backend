package com.threadfit.glucopilot.ai.business.kb.doc.support;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbMedicalTerm;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "这段有没有被动到医学关键信息"的判定（决策 D12 / §4.4）。
 *
 * <h2>为什么是"集合比对"而不是"禁止出现"</h2>
 * 禁止出现药名会让运营连"把'格列美脲'改成'格列美脲片'"都做不到；而真正危险的动作是
 * <b>悄悄改掉剂量与阈值</b>。所以判定写成：编辑前后各扫一遍，得到
 * 「数字+单位」集合与「药名/指标/用药动作」命中集合，<b>两个集合必须完全相同</b>。
 * 运营因此可以改错别字、断行、把假标题降级，但改不动 {@code 2mg}、{@code 7.0%}、{@code 格列美脲}。
 *
 * <h2>为什么不放在 {@code ModerationCategories} 旁边</h2>
 * 那套是社区内容审核的违规类别（色情、诈骗…），语义是"这条内容要不要拦"；
 * 这里是"这次编辑有没有碰到医学事实"。两套词表混在一起，任何一边调整都会误伤另一边。
 */
@Component
    /**
     * <p>医学文本指纹：把一段文字里的「数值+单位」与「词表术语」抽成两个集合。</p>
     * <p>用途是块级编辑的防呆：编辑前后两个集合必须完全相同，否则拒绝保存。
     * 抽集合而不是逐字比对，是为了允许改标点、改措辞，但绝不允许改剂量与药名。
     * 单位匹配按长度倒序（{@code mg/dL} 优先于 {@code mg}），否则会被短单位抢走。</p>
     */
public class MedicalTextGuard {

    /**
     * 兜底单位（表里的 UNIT 词优先，这里只防"词表还没补上"）。
     *
     * <p>顺序重要：长的写前面，避免 {@code mg} 抢在 {@code mg/dL} 前面匹配到半截。
     */
    private static final List<String> FALLBACK_UNITS = List.of(
            "mmol/L", "mg/dL", "μmol/L", "umol/L", "mIU/L", "g/L", "mmHg", "kg/m2", "mg", "g", "ml", "mL",
            "IU", "U", "%", "片", "单位");

    /** 数字后面紧跟的符号串（单位）——不限定字母，{@code %} 与中文单位也要抓到。 */
    private static final Pattern NUMBER = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*([A-Za-z%/μ][A-Za-z0-9%/μ]*)");

    /**
     * 抽取一份"指纹"。
     *
     * @param text  待扫描的正文
     * @param terms 已启用的医学词（一次查库、多块复用）
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     * @param terms 医学术语表（DRUG / METRIC / ACTION），用于块编辑前后的关键信息比对
     */
    public Fingerprint fingerprint(String text, List<KbMedicalTerm> terms) {
        if (text == null || text.isEmpty()) {
            return Fingerprint.EMPTY;
        }
        Set<String> numbers = new LinkedHashSet<>();
        Set<String> hits = new LinkedHashSet<>();
        List<String> units = unitsOf(terms);
        Matcher matcher = NUMBER.matcher(text);
        while (matcher.find()) {
            String unit = matcher.group(2);
            String canonicalUnit = canonical(unit, units);
            if (canonicalUnit != null) {
                // 数值保留原文（7.0 与 7 视为不同：改一位就可能改变临床含义，宁可让运营显式确认）
                numbers.add(matcher.group(1) + canonicalUnit);
            }
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (KbMedicalTerm term : terms) {
            String word = term.getTerm();
            if (word == null || word.isBlank()) {
                continue;
            }
            if (lower.contains(word.toLowerCase(Locale.ROOT))) {
                hits.add(term.getTermType() + ":" + word);
            }
        }
        return new Fingerprint(numbers, hits);
    }

    /**
     * 两份指纹是否一致。
     * @param before 时间上界（不含）
     * @param after 时间下界（不含）
     */
    public boolean same(Fingerprint before, Fingerprint after) {
        return before.numbers().equals(after.numbers()) && before.terms().equals(after.terms());
    }

    /**
     * 差异说明（给人看的，进 422 的 message）。
     *
     * <p>只说"哪一类变了"不点具体值：把 {@code 2mg} 回显给运营本身没有风险，
     * 但回显一大串会撑爆错误响应，而错误信息不该承载正文。
     * @param before 时间上界（不含）
     * @param after 时间下界（不含）
     */
    public String describeChange(Fingerprint before, Fingerprint after) {
        List<String> parts = new ArrayList<>(2);
        if (!before.numbers().equals(after.numbers())) {
            parts.add("数值/单位（" + before.numbers().size() + " → " + after.numbers().size() + "）");
        }
        if (!before.terms().equals(after.terms())) {
            parts.add("药名/指标/用药动作（" + before.terms().size() + " → " + after.terms().size() + "）");
        }
        return parts.isEmpty() ? "" : String.join("、", parts);
    }

    private List<String> unitsOf(List<KbMedicalTerm> terms) {
        List<String> units = new ArrayList<>();
        for (KbMedicalTerm term : terms) {
            if ("UNIT".equals(term.getTermType()) && term.getTerm() != null && !term.getTerm().isBlank()) {
                units.add(term.getTerm().trim());
            }
        }
        units.addAll(FALLBACK_UNITS);
        units.sort((a, b) -> b.length() - a.length());
        return units;
    }

    /** 把 {@code mg} / {@code MG} / {@code mg/dl} 归一到词表里的写法；不是单位则返回 null。 */
    private String canonical(String unit, List<String> units) {
        for (String candidate : units) {
            if (candidate.equalsIgnoreCase(unit)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 一份正文的"医学关键信息集合"。
     *
     * @param numbers 归一后的「数值+单位」，如 {@code 7.0%} / {@code 2mg}
     * @param terms   归一后的「类型:词」，如 {@code DRUG:格列美脲}
     */
    public record Fingerprint(Set<String> numbers, Set<String> terms) {

        /**
         * 空指纹：表示"没有任何数字与术语"，用于非 L2/L3 文档或词表为空时的短路。
         */
        public static final Fingerprint EMPTY = new Fingerprint(Set.of(), Set.of());
    }
}

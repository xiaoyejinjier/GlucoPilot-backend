package com.threadfit.glucopilot.ai.business.kb.doc.support;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbMedicalTerm;
import com.threadfit.glucopilot.ai.business.kb.doc.dto.KbDocDtos.BlockOp;
import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 块级修订的校验与执行（解析设计 §4.4 落地）。
 *
 * <h2>为什么校验和执行写在同一个类里</h2>
 * 五条规则（长度、级别跳变、医学信息不变、总量变化、操作合法）都必须看到"操作前与操作后"的文本，
 * 拆成"先校验器再执行器"会让同一份文本被解读两遍，两处判断一旦分叉（比如合并把两块并成一块、
 * 校验仍按两块算），通过校验的内容就和真正落库的内容不是一个东西。这里一次遍历、边改边判。
 *
 * <h2>四个阈值都是"挡住手滑"而不是"限制能力"</h2>
 * <ul>
 *   <li>{@link #MAX_BLOCK_CHARS}：单块 8000 字，超过说明这不是一个块而是整篇。</li>
 *   <li>{@link #MAX_OPS}：一次 200 个操作，超过请分两次（一次事务里改 2000 处没人能复核）。</li>
 *   <li>{@link #LARGE_CHANGE_RATIO}：总量变化 30% 需要显式确认——"把 3 个假标题降级"不会到 30%，</li>
 *   <li>{@link #MIN_REASON_CHARS}：理由 ≥4 字，它三个月后是唯一能解释"这段为什么和原文不一致"的东西。</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
    /**
     * <p>块级修订的校验与应用器：把一组 op 应用到块序列上，并挡住不该发生的修改。</p>
     * <p>为什么要集中在这里而不是散在 Service：五条规则彼此有关（层级跳级、单块长度、
     * 总字数变化、医学文本锁、越界 op），任何一条漏掉都会让"审阅"这道闸形同虚设。
     * 其中医学文本锁（L2/L3 的"数字+单位"与药名集合不许变）是防运营手滑改剂量的最后一道墙。</p>
     */
public class BlockEditValidator {

    public static final int MAX_BLOCK_CHARS = 8000;

    public static final int MAX_OPS = 200;

    public static final double LARGE_CHANGE_RATIO = 0.30;

    public static final int MIN_REASON_CHARS = 4;

    /** L1 允许改一切；L2/L3 只能改结构与非医学表述。 */
    private static final Set<String> MEDICAL_LOCKED_LEVELS = Set.of("L2", "L3");

    private final MedicalTextGuard guard;

    /**
     * 应用一批操作。
     *
     * @param blocks             当前块序列（来自 {@code blocks_json}）
     * @param riskLevel          文档风险级（L1/L2/L3），决定要不要做医学信息比对
     * @param terms              医学词表（服务层一次查库后传入）
     * @param confirmLargeChange 运营是否已勾选"我知道这条改动很大"
     * @param blocks 块序列（解析结果，按文档顺序，不修改入参）
     * @param ops 块级编辑操作序列（按顺序应用，同一事务）
     * @param riskLevel 风险级别（L1 / L2 / L3），决定块编辑的允许范围
     * @param terms 医学术语表（DRUG / METRIC / ACTION），用于块编辑前后的关键信息比对
     * @param confirmLargeChange 是否已二次确认「总字数变化超过 30%」（true 才允许放行）
     */
    public Outcome apply(List<Block> blocks, List<BlockOp> ops, String riskLevel, List<KbMedicalTerm> terms,
                         boolean confirmLargeChange) {
        if (ops == null || ops.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "至少提交一个修订操作");
        }
        if (ops.size() > MAX_OPS) {
            throw new BizException(ErrorCode.BAD_REQUEST, "一次最多提交 " + MAX_OPS + " 个修订操作");
        }
        List<Block> working = new ArrayList<>(blocks);
        int beforeChars = totalChars(working);
        int changed = 0;
        Set<Integer> touched = new LinkedHashSet<>();
        for (BlockOp op : ops) {
            if (op == null || op.index() == null) {
                throw new BizException(ErrorCode.BAD_REQUEST, "修订操作缺少 index");
            }
            int index = op.index();
            if (index < 0 || index >= working.size()) {
                throw new BizException(ErrorCode.BAD_REQUEST, "块下标越界：" + index);
            }
            String kind = op.op() == null ? "" : op.op().trim().toUpperCase();
            switch (kind) {
                case "UPDATE_TEXT" -> {
                    requireText(op.text());
                    Block target = working.get(index);
                    String original = textOf(target);
                    String updated = normalize(op.text());
                    requireMaxChars(updated);
                    if (isMedicalLocked(riskLevel)) {
                        requireSameMedicalInfo(original, updated, terms, "修改正文");
                    }
                    working.set(index, replaceText(target, updated));
                    touched.add(index);
                    changed++;
                }
                case "UPDATE_LEVEL" -> {
                    Integer level = op.level();
                    if (level == null || level < 0 || level > 3) {
                        throw new BizException(ErrorCode.BAD_REQUEST, "level 只能是 0（降为正文）到 3");
                    }
                    Block target = working.get(index);
                    if (level == 0) {
                        working.set(index, new Block.Paragraph(textOf(target), pageOf(target), null));
                    } else {
                        String text = textOf(target);
                        requireMaxChars(text);
                        working.set(index, new Block.Heading(level, text, pageOf(target), false));
                    }
                    touched.add(index);
                    changed++;
                }
                case "MERGE_NEXT" -> {
                    if (index + 1 >= working.size()) {
                        throw new BizException(ErrorCode.BAD_REQUEST, "没有下一块可以合并（index=" + index + "）");
                    }
                    Block current = working.get(index);
                    Block next = working.get(index + 1);
                    String merged = normalize(textOf(current) + "\n" + textOf(next));
                    requireMaxChars(merged);
                    if (isMedicalLocked(riskLevel)) {
                        requireSameMedicalInfo(textOf(current) + "\n" + textOf(next), merged, terms, "合并相邻块");
                    }
                    working.set(index, replaceText(current, merged));
                    working.remove(index + 1);
                    touched.add(index);
                    changed++;
                }
                case "DELETE_BLOCK" -> {
                    Block target = working.get(index);
                    if (isMedicalLocked(riskLevel)) {
                        // 删掉一段含有剂量/药名的内容，等价于"改"——同样需要拦
                        requireSameMedicalInfo(textOf(target), "", terms, "删除块");
                    }
                    working.remove(index);
                    touched.add(index);
                    changed++;
                }
                case "SPLIT_BLOCK" -> {
                    Block target = working.get(index);
                    String text = textOf(target);
                    int at = op.splitAt() == null ? -1 : op.splitAt();
                    if (at <= 0 || at >= text.length()) {
                        throw new BizException(ErrorCode.BAD_REQUEST, "splitAt 必须落在块内（1..长度-1）");
                    }
                    String head = normalize(text.substring(0, at));
                    String tail = normalize(text.substring(at));
                    requireMaxChars(head);
                    requireMaxChars(tail);
                    if (isMedicalLocked(riskLevel)) {
                        requireSameMedicalInfo(text, head + "\n" + tail, terms, "拆分块");
                    }
                    working.set(index, replaceText(target, head));
                    working.add(index + 1, replaceText(target, tail));
                    touched.add(index);
                    changed++;
                }
                default -> throw new BizException(ErrorCode.BAD_REQUEST, "不支持的修订操作：" + op.op());
            }
        }
        requireLevelChain(working);
        int afterChars = totalChars(working);
        String warning = null;
        if (beforeChars > 0) {
            double ratio = Math.abs(afterChars - beforeChars) / (double) beforeChars;
            if (ratio > LARGE_CHANGE_RATIO) {
                if (!confirmLargeChange) {
                    throw new BizException(ErrorCode.UNPROCESSABLE,
                            "本次修订让总字数变化 " + Math.round(ratio * 100) + "%（超过 "
                                    + Math.round(LARGE_CHANGE_RATIO * 100) + "%），请确认后再提交");
                }
                warning = "总字数变化 " + Math.round(ratio * 100) + "%（已确认）";
            }
        }
        return new Outcome(working, changed, afterChars, warning);
    }

    /**
     * 编辑理由校验（服务层在写库前调用，保证 422 与文案只在一条路径上）。
     * @param reason 操作理由（块级修订必填，≥4 字，进审计）
     */
    public static void requireReason(String reason) {
        if (reason == null || reason.trim().length() < MIN_REASON_CHARS) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "请填写修订理由（至少 " + MIN_REASON_CHARS + " 个字）");
        }
    }

    private void requireSameMedicalInfo(String before, String after, List<KbMedicalTerm> terms, String action) {
        MedicalTextGuard.Fingerprint a = guard.fingerprint(before, terms);
        MedicalTextGuard.Fingerprint b = guard.fingerprint(after, terms);
        if (!guard.same(a, b)) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    action + "会改动医学关键信息（" + guard.describeChange(a, b)
                            + "）：药名、剂量、单位、指标阈值不能在块级修订里改；"
                            + "请驳回源文档并提交新版本");
        }
    }

    /**
     * 标题层级不能跳级（1 → 3 会让 {@code headingPath} 出现空层）。
     *
     * <p>只校验"比上一个标题深不超过 1 级"；回到浅层（3 → 1）永远允许。
     */
    private void requireLevelChain(List<Block> blocks) {
        int last = 0;
        for (Block block : blocks) {
            if (block instanceof Block.Heading heading) {
                if (heading.level() > last + 1) {
                    throw new BizException(ErrorCode.UNPROCESSABLE,
                            "标题层级不能跳级（第 " + (last + 1) + " 级之后直接到第 " + heading.level() + " 级）");
                }
                last = heading.level();
            }
        }
    }

    private static boolean isMedicalLocked(String riskLevel) {
        return riskLevel != null && MEDICAL_LOCKED_LEVELS.contains(riskLevel.trim().toUpperCase());
    }

    private static void requireText(String text) {
        if (text == null || text.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "UPDATE_TEXT 需要非空 text");
        }
    }

    private static void requireMaxChars(String text) {
        if (text != null && text.codePointCount(0, text.length()) > MAX_BLOCK_CHARS) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "单块不能超过 " + MAX_BLOCK_CHARS + " 字（当前 " + text.codePointCount(0, text.length()) + "）");
        }
    }

    private static String normalize(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").strip();
    }

    private static int totalChars(List<Block> blocks) {
        int total = 0;
        for (Block block : blocks) {
            total += textOf(block).codePointCount(0, textOf(block).length());
        }
        return total;
    }

    private static String textOf(Block block) {
        if (block instanceof Block.Heading h) {
            return h.text() == null ? "" : h.text();
        }
        if (block instanceof Block.Paragraph p) {
            return p.text() == null ? "" : p.text();
        }
        if (block instanceof Block.Code c) {
            return c.text() == null ? "" : c.text();
        }
        if (block instanceof Block.Table t) {
            StringBuilder sb = new StringBuilder();
            if (t.caption() != null) {
                sb.append(t.caption()).append('\n');
            }
            if (t.header() != null) {
                sb.append(String.join(" | ", t.header())).append('\n');
            }
            if (t.rows() != null) {
                for (List<String> row : t.rows()) {
                    sb.append(String.join(" | ", row)).append('\n');
                }
            }
            return sb.toString();
        }
        if (block instanceof Block.ImageRef i) {
            return i.alt() == null ? "" : i.alt();
        }
        return "";
    }

    private static int pageOf(Block block) {
        if (block instanceof Block.Heading h) {
            return h.pageNum();
        }
        if (block instanceof Block.Paragraph p) {
            return p.pageNum();
        }
        if (block instanceof Block.Code c) {
            return c.pageNum();
        }
        if (block instanceof Block.Table t) {
            return t.pageNum();
        }
        if (block instanceof Block.ImageRef i) {
            return i.pageNum();
        }
        if (block instanceof Block.PageBreak b) {
            return b.pageNum();
        }
        return 0;
    }

    /** 保留块类型的替换：只换文本，不动标题级别/表格结构之外的属性。 */
    private static Block replaceText(Block block, String text) {
        if (block instanceof Block.Heading h) {
            return new Block.Heading(h.level(), text, h.pageNum(), h.numbered());
        }
        if (block instanceof Block.Paragraph p) {
            return new Block.Paragraph(text, p.pageNum(), p.indent());
        }
        if (block instanceof Block.Code c) {
            return new Block.Code(c.lang(), text, c.pageNum());
        }
        if (block instanceof Block.Table t) {
            // 表格的"文本"是渲染结果，就地改正文没有语义——把整块降级成段落更诚实
            return new Block.Paragraph(text, t.pageNum(), null);
        }
        return new Block.Paragraph(text, pageOf(block), null);
    }

    /**
     * 应用结果。
     *
     * @param blocks   新块序列（可直接编码回 {@code blocks_json}）
     * @param changed  实际生效的操作数
     * @param charCount 新总字数
     * @param warning  给运营的提示（如"总字数变化 42%（已确认）"），无则 null
     */
    public record Outcome(List<Block> blocks, int changed, int charCount, String warning) {
    }
}

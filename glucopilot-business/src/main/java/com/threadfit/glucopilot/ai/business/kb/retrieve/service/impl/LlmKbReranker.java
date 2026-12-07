package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbReranker;
import com.threadfit.glucopilot.ai.client.AiChatClientRegistry;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用底模（flash）做 listwise 重排：把候选片段编号后交给模型，要它只回一串编号。
 *
 * <h2>为什么是 listwise 而不是 cross-encoder</h2>
 * cross-encoder 要在本地跑一个小模型（几十 MB 权重 + 常驻内存），本项目没有 GPU、也不想为一个
 * 检索子步骤引入 PyTorch 依赖；listwise 一次调用就能比较全部候选，代价是 1 次 flash 请求
 * （候选 12 条 × 160 字 ≈ 2.5k 输入 token，实测 0.8~1.5 秒）。评测口径里「名次」这一项
 * 只需要粗略的语义判断，flash 足够。
 *
 * <h2>为什么提示词硬编码而不是进 {@code ai_prompt_template}</h2>
 * 这一段是<b>结构性</b>提示词：输出格式（一串编号）与解析代码强耦合，改格式必须同时改
 * {@link #parseOrder}。走 DB 会让「运营改了提示词 → 解析全失败 → 静默回退到原顺序」这种
 * 故障变得可能且难查。业务口径的提示词（回答风格、免责声明）都在 DB 里，这一条不是。
 *
 * <h2>失败语义</h2>
 * 任何异常、空回复、解析不出编号，都<b>原样返回入参顺序</b>并 WARN。重排只是让第一条更准，
 * 不该成为「查不到」的原因。
 */
@Slf4j
@Component
@RequiredArgsConstructor
    /**
     * <p>listwise 重排：把候选编号后一次交给底模，只要一串编号回来。</p>
     * <p>为什么不逐条打分：pointwise 要调 12 次模型，延迟与费用翻十倍，分数之间也未必可比；
     * listwise 一次调用、天生可比，代价是提示词更长。</p>
     * <p>三个刻意的容错：解析不出编号、回复为空、调用异常——一律<b>原样返回入参顺序</b>。
     * 重排是加分项，不能成为新的失败点。提示词硬编码在本类里，因为它是结构性提示词，
     * 输出格式与解析代码强耦合，放进数据库会出现"改了措辞就静默失效"。</p>
     */
public class LlmKbReranker implements KbReranker {

    /** 送进提示词的每条片段截断长度：够判「讲的是不是同一件事」，又不至于把 12 条撑到 8k token。 */
    static final int SNIPPET_CHARS = 160;

    /** 提示词里最多列多少条候选——与 {@code ai.kb.retrieve.rerank.candidates} 的默认值一致。 */
    static final int MAX_PROMPT_CANDIDATES = 20;

    /** 从模型回复里抠编号：容忍「3,1,5」「3、1、5」「[3] [1]」这类写法。 */
    private static final Pattern NUMBER = Pattern.compile("\\d+");

    private static final String SYSTEM = """
            你是检索结果重排器。用户会给你一个问题，以及若干条从知识库里检索到的候选片段（已编号）。
            你的任务：只按「这条片段对回答该问题的有用程度」排序，与问题无关的排到后面。

            规则：
            1. 只输出编号，按有用程度从高到低，用英文逗号分隔，例如：3,1,5
            2. 不要输出任何解释、标题、序号前缀、代码块或标点以外的字符。
            3. 不许编造编号：只能使用给你的编号，不要重复。
            4. 如果两条片段内容几乎一样，按先出现的优先，不要两条都列。
            5. 如果所有片段都与问题无关，输出一个都不列（空行即可）。
            """;

    private final AiChatClientRegistry registry;

    private final AiKbProperties kbProperties;

    @Override
    /** {@inheritDoc} */
    /**
     * 重排是否可用：配置开启 **且** 底模客户端可用。
     * @return 两者同时成立时为 true；调用方据此整段跳过，不产生额外的模型调用
     */
    public boolean available() {
        return kbProperties.getRetrieve().getRerank().isEnabled() && registry.utilityAvailable();
    }

    @Override
    /** {@inheritDoc} */
    /**
     * 一次 listwise 重排。
     * <p>候选被截断到 {@code MAX_PROMPT_CANDIDATES} 条（提示词长度上限）；
     * 模型只回编号，{@code parseOrder} 容忍三种写法；未列到的候选按原序补在后面，
     * 保证<b>不丢候选</b>。任何异常/空回复/解析不出编号，原样返回入参顺序。</p>
     * @param query 用户问题（用来判断"哪一段更相关"）
     * @param candidates 候选片段
     * @return 重排后的列表（长度与入参一致，顺序可能变化）
     * @param query 检索问句或 SQL 条件（按方法说明）
     * @param candidates 候选片段（已融合排序前的候选集）
     */
    public List<KbPassage> rerank(String query, List<KbPassage> candidates) {
        if (!available() || candidates == null || candidates.size() < 2) {
            return candidates;
        }
        if (query == null || query.isBlank()) {
            return candidates;
        }
        List<KbPassage> input = candidates.size() > MAX_PROMPT_CANDIDATES
                ? candidates.subList(0, MAX_PROMPT_CANDIDATES)
                : candidates;
        long started = System.currentTimeMillis();
        try {
            ChatClient client = registry.utilityClient();
            if (client == null) {
                return candidates;
            }
            String reply = client.prompt()
                    // 必须用 messages(...) 而不是 user(...)：后者会把入参当模板渲染，
                    // 片段正文里的花括号会被当成模板变量直接抛错（社区审核那次踩过）。
                    .messages(new SystemMessage(SYSTEM), new UserMessage(prompt(query, input)))
                    .call()
                    .content();
            List<Integer> order = parseOrder(reply, input.size());
            if (order.isEmpty()) {
                log.info("知识库重排未给出可用顺序，沿用融合顺序 query={} 候选={}", shortOf(query), input.size());
                return candidates;
            }
            List<KbPassage> reordered = applyOrder(input, order);
            log.info("知识库重排 query={} 候选={} 模型给出={} 首条={} 耗时={}ms",
                    shortOf(query), input.size(), order.size(),
                    reordered.isEmpty() ? "-" : reordered.get(0).chunkId(),
                    System.currentTimeMillis() - started);
            return reordered;
        } catch (RuntimeException e) {
            log.warn("知识库重排失败，沿用融合顺序 query={} 候选={}：{}", shortOf(query), input.size(), e.toString());
            return candidates;
        }
    }

    /** 拼用户消息：问题 + 编号片段（标题/小节/正文摘要）。 */
    static String prompt(String query, List<KbPassage> candidates) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("问题：").append(query.trim()).append('\n').append('\n').append("候选片段：").append('\n');
        for (int i = 0; i < candidates.size(); i++) {
            KbPassage passage = candidates.get(i);
            sb.append('[').append(i + 1).append("] 《").append(nullToEmpty(passage.title())).append('》');
            if (passage.headingPath() != null && !passage.headingPath().isBlank()) {
                sb.append(" 小节：").append(passage.headingPath());
            }
            sb.append('\n').append(snippet(passage.text())).append('\n');
        }
        return sb.toString();
    }

    /**
     * 解析模型回复里的编号，返回<b>0 基</b>下标序列（去重、丢弃越界）。
     *
     * @param reply 模型回复，可为 null
     * @param size  候选条数
     */
    static List<Integer> parseOrder(String reply, int size) {
        Set<Integer> seen = new LinkedHashSet<>();
        if (reply == null || reply.isBlank() || size <= 0) {
            return List.of();
        }
        Matcher matcher = NUMBER.matcher(reply);
        while (matcher.find() && seen.size() < size) {
            int index;
            try {
                index = Integer.parseInt(matcher.group());
            } catch (NumberFormatException e) {
                continue;
            }
            if (index >= 1 && index <= size) {
                seen.add(index - 1);
            }
        }
        return new ArrayList<>(seen);
    }

    /** 按给定顺序重排，未出现的候选按原顺序补在后面（保证不丢候选，裁剪交给调用方）。 */
    static List<KbPassage> applyOrder(List<KbPassage> candidates, List<Integer> order) {
        List<KbPassage> result = new ArrayList<>(candidates.size());
        Set<Integer> taken = new LinkedHashSet<>();
        for (Integer index : order) {
            if (index != null && index >= 0 && index < candidates.size() && taken.add(index)) {
                result.add(candidates.get(index));
            }
        }
        for (int i = 0; i < candidates.size(); i++) {
            if (!taken.contains(i)) {
                result.add(candidates.get(i));
            }
        }
        return result;
    }

    private static String snippet(String text) {
        if (text == null || text.isBlank()) {
            return "（无正文）";
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() > SNIPPET_CHARS ? flat.substring(0, SNIPPET_CHARS) + "…" : flat;
    }

    private static String shortOf(String query) {
        String flat = query == null ? "" : query.replaceAll("\\s+", " ").trim();
        return flat.length() > 30 ? flat.substring(0, 30) + "…" : flat;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}

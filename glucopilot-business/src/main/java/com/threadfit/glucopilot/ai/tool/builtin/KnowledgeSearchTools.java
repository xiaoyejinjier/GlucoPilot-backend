package com.threadfit.glucopilot.ai.tool.builtin;

import com.threadfit.glucopilot.ai.business.kb.query.dto.KbQueryRecord;
import com.threadfit.glucopilot.ai.business.kb.query.service.KbQueryRecorder;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbRetriever;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolContext;
import com.threadfit.glucopilot.common.util.JsonUtils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 知识库检索工具（{@code search_knowledge}）。
 *
 * <p>用途是「官方资料里怎么说的」——用药说明、指标解释、产品手册这类内容由人审过、有版本，
 * 比模型的参数知识可信。工具只把原文片段交回去，<b>不生成结论</b>：答案怎么组织由对话模型决定，
 * 但必须标出处。
 *
 * <p>四条刻意的限制：
 * <ul>
 *   <li><b>条数封顶 5 条、单条 ≤400 字</b>：再多会把当前话题挤出上下文；</li>
 *   <li><b>只返回已发布且在有效期内的块</b>：过滤在检索层做（回源校验），工具这层不再判断；</li>
 *   <li><b>空结果要明说没收录</b>：这一行的 {@code hint} 会把话术直接给模型，
 *       避免它把"没查到"说成"我知道但没写"。</li>
 *   <li><b>库表缺失要说「未启用」而不是「没收录」</b>：工具是无条件装配的，
 *       没初始化知识库的环境照样会调它；这时回 {@code enabled=false}，
 *       让模型知道"这套能力没开"，而不是"官方没写过"（后者对用户是误导）。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
    /**
     * <p>给模型用的知识库检索工具：{@code search_knowledge}。</p>
     * <p>返回结构刻意"可引用"：每条片段带 {@code docId/docVersion/chunkId/title/section}，
     * 模型回答时照着写出处即可；{@code hint} 负责"没命中"时说清是"未收录"而不是"没有这个病"。
     * 说明书类文档会在 {@code hint} 末尾附一句版本提示（不放进系统提示，避免打断前缀缓存）。</p>
     */
public class KnowledgeSearchTools {

    /**
     * 默认给 3 条，不是 5 条。
     *
     * <p>依据是评测（36 条用例 / 22 篇语料）：topK=5 相对 topK=3 一条召回都没多，
     * MRR 反而从 0.9630 掉到 0.9120、引用准确率从 62.0% 掉到 41.1% —— 多出来的两条
     * 几乎都是邻近主题的噪声，既稀释上下文也挤占当前话题。模型自己认为不够时可以
     * 再调大 {@code limit}（上限 5），但默认值不该让"随手一查"就灌进噪声。</p>
     */
    private static final int DEFAULT_LIMIT = 3;

    private static final int MAX_LIMIT = 5;

    private static final int QUERY_MIN_CHARS = 2;

    private static final int QUERY_MAX_CHARS = 60;

    private final KbRetriever kbRetriever;

    private final KbQueryRecorder queryRecorder;

    private final JsonUtils jsonUtils;

    @Tool(
            name = "search_knowledge",
            description =
                    "检索官方知识库（用药说明、指标解释、注意事项、产品使用说明），返回原文片段与出处。"
                            + "用户问到具体药物剂量与禁忌、指标含义、检查结果解释、App 功能怎么用时使用；"
                            + "回答必须基于返回的原文，并说明出自哪篇文档；"
                            + "返回为空说明知识库没有收录，要如实说不知道，不要用你自己的知识补一段；"
                            + "说明书类结果的 items 里带 appVersion，hint 里可能有版本兼容提示，回答要转述；"
                            + "若返回 enabled=false，说明当前环境未启用知识库，请直接用你自己的知识回答并说明未引用官方资料。")
    /**
     * 检索知识库。
     * @param query 用户问题（已由工具层做指代改写前的原句）
     * @param category 类目过滤（MEDICAL/PRODUCT），空则不限
     * @param limit 最多几条片段，服务端夹到 [1, 5]
     * @param toolContext 工具上下文，用来取当前用户（用于审计与越权边界）
     * @return JSON 字符串：命中列表、是否降级、给模型的提示语
     */
    public String searchKnowledge(
            @ToolParam(description = "要查的问题或关键词，2~60 个字，例如「二甲双胍常见不良反应」「餐后血糖目标」")
                    String query,
            @ToolParam(required = false, description = "只查某一类：MEDICAL 医学知识 / PRODUCT 产品手册，不填为不限")
                    String category,
            @ToolParam(required = false, description = "返回条数，1~5，默认 3")
                    Integer limit,
            ToolContext toolContext) {

        Long userId = AiToolContext.optionalLong(toolContext, AiToolContext.USER_ID);
        String keyword = normalize(query);
        if (keyword == null) {
            return error("检索词不能为空，请给出要查的问题或关键词");
        }
        if (keyword.length() < QUERY_MIN_CHARS) {
            return error("检索词太短，请给出至少 " + QUERY_MIN_CHARS + " 个字，例如「二甲双胍禁忌」");
        }
        if (keyword.length() > QUERY_MAX_CHARS) {
            return error("检索词太长，请控制在 " + QUERY_MAX_CHARS + " 个字以内");
        }
        String normalizedCategory = normalizeCategory(category);
        if (normalizedCategory == null && category != null && !category.isBlank()) {
            return error("类别只能是 MEDICAL 或 PRODUCT，不填表示不限");
        }
        int size = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(limit, MAX_LIMIT));

        KbRetrieveResult result;
        try {
            result = kbRetriever.retrieve(KbRetrieveQuery.of(keyword, normalizedCategory, size));
        } catch (DataAccessException e) {
            // 库表缺失 ≠ 检索失败：有些环境根本没初始化知识库（没跑过 V105+，或压根没打算启用），
            // 工具却因为无条件装配照样暴露给模型。这时必须说「未启用」——
            // 说「没收录」会让模型以为"我们查过了、官方没写过"，反而是更糟的误导。
            if (missingSchema(e)) {
                log.warn("工具 search_knowledge 未启用：知识库表不可用 userId={} query={} 原因={}",
                        userId, keyword, rootMessage(e));
                return notEnabled();
            }
            log.error("工具 search_knowledge 检索失败 userId={} query={}", userId, keyword, e);
            return error("检索知识库时出错，请稍后重试；不要用你自己的知识代替检索结果");
        } catch (RuntimeException e) {
            log.error("工具 search_knowledge 检索失败 userId={} query={}", userId, keyword, e);
            return error("检索知识库时出错，请稍后重试；不要用你自己的知识代替检索结果");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("enabled", true);
        payload.put("query", keyword);
        payload.put("category", normalizedCategory);
        payload.put("hitCount", result.passages().size());
        payload.put("degraded", result.degraded());
        payload.put("items", items(result.passages()));
        payload.put("hint", joinHint(result.note(), versionHint(result.passages())));
        // 审计：记的是"谁在哪条消息上问了什么、两路各召回几条、最终给了哪几块"。
        // 放在这里而不是 KbRetriever 里，因为只有工具层拿得到 userId/sessionId/userMsgId；
        // 记录器自己吞异常，所以这一行不会让工具失败。
        queryRecorder.record(new KbQueryRecord(
                userId,
                AiToolContext.optionalLong(toolContext, AiToolContext.SESSION_ID),
                AiToolContext.optionalLong(toolContext, AiToolContext.USER_MSG_ID),
                keyword,
                normalizedCategory,
                result));
        log.info("工具 search_knowledge 执行 userId={} query={} category={} 命中 {} 降级 {}",
                userId, keyword, normalizedCategory, result.passages().size(), result.degraded());
        return jsonUtils.toJson(payload);
    }

    private static List<Map<String, Object>> items(List<KbPassage> passages) {
        List<Map<String, Object>> list = new ArrayList<>(passages.size());
        for (KbPassage passage : passages) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("docId", passage.docId());
            map.put("docVersion", passage.docVersion());
            map.put("chunkId", passage.chunkId());
            map.put("title", passage.title());
            map.put("category", passage.category());
            map.put("appVersion", passage.appVersionLabel());
            map.put("section", passage.headingPath());
            map.put("text", passage.text());
            map.put("truncated", passage.truncated());
            list.add(map);
        }
        return list;
    }

    /**
     * 说明书类结果的「版本兼容提示」。
     *
     * <p>为什么不写进系统提示：说明书版本是每轮可能不同的内容，一旦进系统提示就会打断前缀缓存
     * （命中率从 90% 那一档掉到 20% 那一档）；放在工具结果的 {@code hint} 里，模型看到的成本
     * 只有一次工具调用，且只在这一轮生效。</p>
     *
     * <p>只在命中里出现 {@code PRODUCT} 且确实填了版本标签时才加：医学文档没有版本概念，
     * 硬塞一句"版本可能不同"会让模型对用药说明也加上免责话术。</p>
     */
    private static String versionHint(List<KbPassage> passages) {
        Set<String> labels = new LinkedHashSet<>();
        for (KbPassage passage : passages) {
            if ("PRODUCT".equals(passage.category())
                    && passage.appVersionLabel() != null
                    && !passage.appVersionLabel().isBlank()) {
                labels.add(passage.appVersionLabel().trim());
            }
        }
        if (labels.isEmpty()) {
            return "";
        }
        if (labels.size() == 1) {
            return "以上是「" + labels.iterator().next() + "」版的说明；如果用户用的不是这个版本，个别入口可能不同，回答时要提一句。";
        }
        return "以上说明来自多个版本（" + String.join(" / ", labels)
                + "），回答时请说明该功能对应的版本；用户版本不同则个别入口可能不同。";
    }

    private static String joinHint(String note, String extra) {
        String base = note == null ? "" : note;
        if (extra == null || extra.isBlank()) {
            return base.isEmpty() ? null : base;
        }
        return base.isEmpty() ? extra : base + " " + extra;
    }

    private static String normalize(String text) {
        if (text == null) {
            return null;
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.isEmpty() ? null : flat;
    }

    private static String normalizeCategory(String category) {
        String raw = normalize(category);
        if (raw == null) {
            return null;
        }
        String upper = raw.toUpperCase(Locale.ROOT);
        return "MEDICAL".equals(upper) || "PRODUCT".equals(upper) ? upper : null;
    }

    private String error(String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("error", message);
        return jsonUtils.toJson(map);
    }

    /**
     * 知识库未启用时的回执。
     *
     * <p>{@code enabled=false} 是有意的结构性区分：模型看到它会明白"这套能力没开"，
     * 而不是"开了但官方没写过"。后者会让它在回答里加一句"知识库中没有相关内容"，
     * 对一个根本没建库的环境而言，这是对用户撒谎。
     */
    private String notEnabled() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("enabled", false);
        map.put("hitCount", 0);
        map.put(
                "hint",
                "当前环境尚未启用知识库检索（知识库表未初始化）。请直接用你自己的知识回答，"
                        + "并说明结论没有引用官方资料；不要说「知识库里没有」，因为这次根本没有查成。");
        return jsonUtils.toJson(map);
    }

    /**
     * 判断这个数据访问异常是不是"表/库不存在"。
     *
     * <p>不按异常子类判断：MySQL 抛 {@code BadSqlGrammarException}、H2 抛的也是同一族，
     * 但不同驱动/连接池包出来的层级不一样，按错误文本更稳。只认"缺表缺库"这一类，
     * 连不上库（网络/密码）仍走错误分支——那是运维要看的故障，不该被降级成"未启用"。
     */
    private static boolean missingSchema(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            String message = current.getMessage();
            if (message == null) {
                continue;
            }
            String lower = message.toLowerCase(Locale.ROOT);
            if (lower.contains("doesn't exist")
                    || lower.contains("does not exist")
                    || lower.contains("unknown table")
                    || lower.contains("unknown column")
                    || lower.contains("table not found")
                    || lower.contains("表不存在")
                    || lower.contains("不存在")) {
                return true;
            }
            if (current == current.getCause()) {
                break;
            }
        }
        return false;
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null ? current.getClass().getSimpleName() : message;
    }
}

package com.threadfit.glucopilot.community.moderation.service;

import static com.threadfit.glucopilot.community.shared.support.ProjectionValues.*;

import com.threadfit.glucopilot.ai.business.moderation.dto.ModerationVerdict;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.community.article.dto.PublicationDtos;
import com.threadfit.glucopilot.community.article.service.CommunityPublicationService;
import com.threadfit.glucopilot.community.moderation.entity.CommunityModerationHit;
import com.threadfit.glucopilot.community.moderation.mapper.CommunityModerationMapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 社区审核队列：用业务表自己当队列（不引 MQ）。
 *
 * <h2>抢占式消费</h2>
 *
 * {@code SELECT … FOR UPDATE SKIP LOCKED} 让多实例各自取到不同的行，不会重复审核同一条内容； 抢占后把状态置成"审核中"，再由 {@link
 * #finish} 用<b>状态 + 版本号</b>做条件更新， 因此"审核结果写回"只会发生一次（迟到的重复结果影响 0 行）。
 *
 * <h2>僵尸任务</h2>
 *
 * 进程在"审核中"阶段崩溃时，行会一直停在 AI_REVIEWING。{@link #claim()} 每次先把 超过 3 分钟没动静的行打回 AI_ERROR（可被人工重试），避免永久卡住。
 *
 * <h2>为什么审核结论与命中的写入必须在同一事务</h2>
 *
 * 结论（state/ai_*）与证据（{@code community_moderation_hit}）是同一件事的两面： 只写结论会让运营无法解释"为什么判它违规"，只写证据则页面看不到结论。
 */
@Service
public class CommunityModerationQueue {

    /** "审核中"超过这个时长视为僵尸任务（进程崩溃/超时未回收）。 */
    static final int STALE_MINUTES = 3;

    /** 审核目标的两种类型，与 {@code community_moderation_hit.target_type} / 日志表口径一致。 */
    public static final String ARTICLE = "ARTICLE";

    public static final String COMMENT = "COMMENT";

    /**
     * 一条待审内容。
     *
     * @param targetType {@link #ARTICLE} 或 {@link #COMMENT}
     * @param id 业务主键（文章是 news_id，评论是 comment_id）
     * @param revision 文章版本号；评论为 null（评论没有版本概念，编辑即新内容）
     * @param title 文章标题；评论为 null
     * @param body 正文
     * @param tags 文章标签；评论为空列表
     */
    public record Job(
            String targetType,
            long id,
            Integer revision,
            String title,
            String body,
            List<String> tags) {

        /** 文章 Job 的便捷构造（保持调用方写法不变）。 */
        public Job(long id, int revision, String title, String body, List<String> tags) {
            this(ARTICLE, id, revision, title, body, tags);
        }

        public boolean isComment() {
            return COMMENT.equals(targetType);
        }
    }

    private final CommunityModerationMapper mapper;

    private final TransactionTemplate tx;

    private final CommunityPublicationService publication;

    public CommunityModerationQueue(
            CommunityModerationMapper mapper,
            PlatformTransactionManager transactions,
            CommunityPublicationService publication) {
        this.mapper = mapper;
        this.tx = new TransactionTemplate(transactions);
        this.publication = publication;
    }

    /**
     * 取一条待审内容并置为"审核中"；两类都为空时返回 null。
     *
     * <p><b>文章优先</b>：文章的发布被初审卡着（用户看不到自己的文章），而评论是先发后审（已经可见）， 所以同等条件下先结文章，用户感知的等待时间最短。
     */
    public Job claim() {
        Job article = claimArticle();
        return article != null ? article : claimComment();
    }

    /** 取一条待审文章并置为"审核中"；没有待审内容时返回 null。 */
    public Job claimArticle() {
        return tx.execute(
                status -> {
                    mapper.expireArticleClaims(dbNow().minusMinutes(STALE_MINUTES));
                    var rows =
                            mapper.claimArticle().stream()
                                    .map(
                                            rs ->
                                                    new Job(
                                                            longValue(rs, "news_id"),
                                                            intValue(rs, "revision"),
                                                            text(rs, "title"),
                                                            text(rs, "content_body"),
                                                            List.of()))
                                    .collect(
                                            java.util.stream.Collectors.toCollection(
                                                    ArrayList::new));
                    if (rows.isEmpty()) {
                        return null;
                    }
                    Job row = rows.getFirst();
                    mapper.markArticleReviewing(row.id());
                    return new Job(
                            row.id(),
                            row.revision(),
                            row.title(),
                            row.body(),
                            publication.tags(row.id()).stream()
                                    .map(PublicationDtos.Tag::name)
                                    .toList());
                });
    }

    /**
     * 取一条待审评论并置为"审核中"；没有待审内容时返回 null。
     *
     * <p>僵尸任务的处理与文章不同：评论被回收成 {@code PENDING} <b>重新排队</b>， 而不是直接判错——评论没有"人工重试"按钮，判错就意味着一批评论永远停在未审状态。
     */
    public Job claimComment() {
        return tx.execute(
                status -> {
                    mapper.expireCommentClaims(dbNow().minusMinutes(STALE_MINUTES));
                    var rows =
                            mapper.claimComment().stream()
                                    .map(
                                            rs ->
                                                    new Job(
                                                            COMMENT,
                                                            longValue(rs, "id"),
                                                            null,
                                                            null,
                                                            text(rs, "content"),
                                                            List.of()))
                                    .collect(
                                            java.util.stream.Collectors.toCollection(
                                                    ArrayList::new));
                    if (rows.isEmpty()) {
                        return null;
                    }
                    Job row = rows.getFirst();
                    mapper.markCommentReviewing(row.id());
                    return row;
                });
    }

    /**
     * MQ 消费路径：按消息里的 {@code type + id + revision} 精确抢占一条内容。
     *
     * <p>返回 {@code false} 的四种情况都等于"这条消息不必再处理"，调用方直接 ack：已被别的实例抢走（状态已不是待审）、 作者已改稿（版本号对不上）、内容被删、消息本身缺版本号。把它们当失败去重投只会让同一条消息在
     * DLQ 里打转。
     */
    public boolean claimById(String targetType, long id, Integer revision) {
        return Boolean.TRUE.equals(
                tx.execute(
                        status -> {
                            if (COMMENT.equals(targetType)) {
                                if (mapper.lockCommentForReview(id).isEmpty()) {
                                    return false;
                                }
                                mapper.markCommentReviewing(id);
                                return true;
                            }
                            if (revision == null) {
                                return false;
                            }
                            if (mapper.lockArticleForReview(id, revision).isEmpty()) {
                                return false;
                            }
                            mapper.markArticleReviewing(id);
                            return true;
                        }));
    }

    /**
     * 抢占之后再读正文交给审核能力（不加锁：行此刻已经是"审核中"，只有持有者会读）。
     *
     * @return 内容已被删除或改版时返回 null，调用方按"不用再审"处理
     */
    public Job load(String targetType, long id, Integer revision) {
        if (COMMENT.equals(targetType)) {
            var rows = mapper.selectCommentContent(id);
            return rows.isEmpty()
                    ? null
                    : new Job(COMMENT, id, null, null, text(rows.getFirst(), "content"), List.of());
        }
        if (revision == null) {
            return null;
        }
        var rows = mapper.selectArticleContent(id, revision);
        if (rows.isEmpty()) {
            return null;
        }
        var rs = rows.getFirst();
        return new Job(
                id,
                revision,
                text(rs, "title"),
                text(rs, "content_body"),
                publication.tags(id).stream().map(PublicationDtos.Tag::name).toList());
    }

    /**
     * 执行失败、准备重试时把内容放回待审队列（条件更新，只回滚自己抢到的那一版）。
     *
     * <p>不放回的话，行会一直停在"审核中"，要等 3 分钟僵尸回收才重新可抢——重投的消息那时早就被 ack 掉了。
     */
    public void release(String targetType, long id, Integer revision) {
        tx.execute(
                status -> {
                    if (COMMENT.equals(targetType)) {
                        mapper.releaseCommentClaim(id);
                    } else if (revision != null) {
                        mapper.releaseArticleClaim(id, revision);
                    }
                    return null;
                });
    }

    /**
     * 僵尸任务回收：把卡在"审核中"超过 {@link #STALE_MINUTES} 的行打回待审。
     *
     * <p>MQ 成为主通道后这里仍要跑：消费者进程在"审核中"状态崩溃时，消息已经被 ack（或留在 DLQ 等待重投）， 数据库那一行却不会自己回到待审。
     */
    public void reclaimStale() {
        tx.execute(
                status -> {
                    LocalDateTime before = dbNow().minusMinutes(STALE_MINUTES);
                    mapper.expireArticleClaims(before);
                    mapper.expireCommentClaims(before);
                    return null;
                });
    }

    /**
     * 与写入端同一个时钟。
     *
     * <p>{@code ai_claimed_at}/{@code created_at} 是数据库的 {@code CURRENT_TIMESTAMP} 写的，而进程时钟在两个容器里
     * 常常差 8 小时。用 JVM 时间做「多久算旧」的阈值，会把刚抢到的任务立刻判成超时并回收成 PENDING，
     * 后续 {@code finish} 的 {@code WHERE ai_status='REVIEWING'} 就命中 0 行——表现为审核结论永远写不进去。
     */
    private LocalDateTime dbNow() {
        LocalDateTime db = mapper.selectDbNow();
        return db != null ? db : LocalDateTime.now();
    }

    /**
     * 写回一篇的审核结论（含证据与日志），同事务完成。
     *
     * <p>状态映射与 V31 完全一致，前端 {@code CommunityReviewView} 的映射表因此不用改： PASS →
     * PENDING_ADMIN（进人工终审）、REJECT → AI_REJECTED、其余 → AI_ERROR。
     *
     * @param verdict 判定结果（含类别/严重度/置信度）
     * @param model 本轮模型编码（可为空串）
     * @param promptVer 提示词版本标签，如 {@code moderation@v1}；用于事后复现"当时用的是哪一版"
     * @return true = 本次真的写回（false 表示已被并发处理或版本已变，属正常竞争）
     */
    public boolean finish(Job job, ModerationVerdict verdict, String model, String promptVer) {
        return job.isComment()
                ? finishComment(job, verdict, model, promptVer)
                : finishArticle(job, verdict, model, promptVer);
    }

    private boolean finishArticle(
            Job job, ModerationVerdict verdict, String model, String promptVer) {
        return Boolean.TRUE.equals(
                tx.execute(
                        status -> {
                            String nextState =
                                    switch (verdict.verdict()) {
                                        case ModerationVerdict.PASS -> "PENDING_ADMIN";
                                        case ModerationVerdict.REJECT -> "AI_REJECTED";
                                        default -> "AI_ERROR";
                                    };
                            String reason = cut(verdict.reason(), 1000);
                            int changed =
                                    mapper.finishArticle(
                                            nextState,
                                            verdict.verdict(),
                                            reason,
                                            cut(model, 128),
                                            verdict.categoryCode(),
                                            verdict.isReject() ? verdict.severity() : null,
                                            verdict.isReject() ? verdict.confidence() : null,
                                            cut(promptVer, 32),
                                            job.id(),
                                            job.revision());
                            if (changed != 1) {
                                return false;
                            }
                            insertHits(
                                    ARTICLE,
                                    job.id(),
                                    job.revision(),
                                    job.body(),
                                    verdict,
                                    model,
                                    promptVer,
                                    reason);
                            publication.log(
                                    ARTICLE,
                                    job.id(),
                                    job.revision(),
                                    "AI",
                                    null,
                                    verdict.verdict(),
                                    reason);
                            return true;
                        }));
    }

    /**
     * 写回一条评论的审核结论。
     *
     * <p><b>先发后审</b>：命中 REJECT 立即 {@code is_hidden=1}（从公开列表消失）， 由管理端的恢复接口兜底误杀；{@code ERROR}
     * <b>不隐藏</b>——模型故障时把所有新评论藏起来 等于社区停摆，但 {@code ai_verdict=ERROR} 也不等于通过，运营可按它筛出来复查。
     *
     * <p>{@code is_hidden} 的写法是"只升不降"（REJECT 置 1，其余保持原值）：管理员可能在评论还在排队时 就先手动隐藏了它，此时 AI 随后给出的
     * PASS/ERROR 不该把人工决定悄悄推翻——机器能加严， 不能替人放宽，放宽只能由人在管理端做。
     */
    private boolean finishComment(
            Job job, ModerationVerdict verdict, String model, String promptVer) {
        return Boolean.TRUE.equals(
                tx.execute(
                        status -> {
                            String reason = cut(verdict.reason(), 1000);
                            int changed =
                                    mapper.finishComment(
                                            verdict.verdict(),
                                            reason,
                                            cut(model, 128),
                                            verdict.categoryCode(),
                                            verdict.isReject() ? verdict.severity() : null,
                                            verdict.isReject() ? verdict.confidence() : null,
                                            cut(promptVer, 32),
                                            verdict.isReject(),
                                            job.id());
                            if (changed != 1) {
                                return false;
                            }
                            insertHits(COMMENT, job.id(), null, job.body(), verdict, model, promptVer, reason);
                            publication.log(
                                    COMMENT, job.id(), null, "AI", null, verdict.verdict(), reason);
                            return true;
                        }));
    }

    /**
     * 管理端主动隐藏 / 恢复一条评论（人工兜底）。
     *
     * <p>两个方向都只动 {@code is_hidden} 一列，<b>不改写 {@code ai_verdict}</b>：
     * "机器判它违规"是发生过的事实，删掉它就再也解释不清"为什么这条被隐藏过"。 反过来，管理员把一条 AI 判通过的正常评论藏起来时，{@code ai_verdict} 仍是
     * PASS—— 那正是"人工否决了机器结论"，两边都留着才解释得清。 每次真实的状态变化写一条 {@code community_moderation_log}（ADMIN +
     * HIDE/RESTORE），可追溯。
     *
     * @param hidden true 隐藏，false 恢复显示
     * @return false 表示这条评论已经处于目标状态（幂等，不报错）
     * @throws BizException 评论不存在或已被逻辑删除
     */
    public boolean setCommentHidden(long opsId, long commentId, boolean hidden) {
        return applyVisibility(opsId, commentId, hidden, true);
    }

    /**
     * 管理端恢复被机器隐藏的评论（误杀兜底，历史入口，等价于 {@code setCommentHidden(…, false)}）。
     *
     * <p>与 {@link #setCommentHidden} 的差别只在"评论不存在"时的语义：这里保持静默返回 false，
     * 因为恢复接口从上线起就声明了幂等（运营重复点击、列表数据过期都不该报错）。
     *
     * @return false 表示这条评论不存在或当前并未隐藏（幂等，不报错）
     */
    public boolean restoreComment(long opsId, long commentId) {
        return applyVisibility(opsId, commentId, false, false);
    }

    /**
     * @param requireExists true 时评论不存在/已删除抛 404（管理端主动操作需要明确失败）， false 时静默返回 false（历史恢复接口的幂等语义）
     */
    private boolean applyVisibility(
            long opsId, long commentId, boolean hidden, boolean requireExists) {
        return Boolean.TRUE.equals(
                tx.execute(
                        status -> {
                            // 行锁 + 读当前值：判断"是否真的需要变"，避免重复点击写出重复日志。
                            List<Integer> current =
                                    mapper.lockCommentVisibility(commentId, requireExists);
                            if (current.isEmpty()) {
                                if (requireExists) {
                                    throw new BizException(ErrorCode.NOT_FOUND, "评论不存在或已删除");
                                }
                                return false;
                            }
                            if ((current.getFirst() == 1) == hidden) {
                                return false;
                            }
                            mapper.setCommentHidden(hidden ? 1 : 0, commentId);
                            publication.log(
                                    COMMENT,
                                    commentId,
                                    null,
                                    "ADMIN",
                                    opsId,
                                    hidden ? "HIDE" : "RESTORE",
                                    hidden ? "管理员主动隐藏评论" : "管理员恢复被 AI 隐藏的评论");
                            return true;
                        }));
    }

    /**
     * 写入命中明细（只追加；只存元数据，不存原文）。
     *
     * <p>位置与哈希是<b>反查出来的</b>，不是模型给的：模型只回吐 {@code evidence}（命中原句，≤40 字），
     * 这里拿它在正文里找位置，算出 1 基的 {@code start_offset}/{@code end_offset} 与 {@code snippet_hash}。
     * 好处是不给模型增加输出负担，也不会让它编造偏移；找不到（模型改写了原句）时偏移留空、
     * 只留哈希，复核时仍能判断"是不是同一句"。
     */
    void insertHits(
            String targetType,
            long targetId,
            Integer revision,
            String body,
            ModerationVerdict verdict,
            String model,
            String promptVer,
            String reason) {
        if (!verdict.isReject() || verdict.hits().isEmpty()) {
            return;
        }
        List<CommunityModerationHit> batch =
                verdict.hits().stream()
                        .map(
                                hit -> {
                                    var row = new CommunityModerationHit();
                                    row.setTargetType(targetType);
                                    row.setTargetId(targetId);
                                    row.setRevision(revision);
                                    row.setCategoryCode(hit.category().code());
                                    row.setSeverity(hit.severity());
                                    row.setConfidence(hit.confidence());
                                    row.setReason(cut(reason, 500));
                                    row.setModelCode(cut(model, 128));
                                    row.setPromptVer(cut(promptVer, 32));
                                    var span = locate(body, hit.excerpt());
                                    if (span != null) {
                                        row.setStartOffset(span.start());
                                        row.setEndOffset(span.end());
                                        row.setSnippetLen(span.end() - span.start());
                                        row.setSnippetHash(sha256Hex(body.substring(span.start() - 1, span.end() - 1)));
                                    } else if (hit.excerpt() != null && !hit.excerpt().isBlank()) {
                                        // 定位失败也要留「是不是同一句」的指纹：只存哈希与长度，不存原文
                                        String raw = hit.excerpt().strip();
                                        row.setSnippetLen(raw.length());
                                        row.setSnippetHash(sha256Hex(raw));
                                    }
                                    return row;
                                })
                        .toList();
        mapper.insertHits(batch);
    }

    /**
     * 在正文里定位模型回吐的命中原句，返回 1 基的 {@code [start, end)}（end 不含）。
     *
     * <p>模型经常多带/少带一两个字符（去掉标点、把"。"换成"、"），所以逐级退让：
     * 整句 → 去掉首尾标点 → 前 20/12 字。都找不到返回 {@code null}，宁可偏移留空也不猜。
     */
    static Span locate(String body, String excerpt) {
        if (body == null || body.isEmpty() || excerpt == null) {
            return null;
        }
        String needle = excerpt.strip();
        if (needle.isEmpty()) {
            return null;
        }
        int idx = body.indexOf(needle);
        if (idx >= 0) {
            return new Span(idx + 1, idx + 1 + needle.length());
        }
        String trimmed = needle.replaceAll("^[\\s\\p{Punct}，。！？；：、“”‘’（）《》…—]+", "")
                .replaceAll("[\\s\\p{Punct}，。！？；：、“”‘’（）《》…—]+$", "");
        if (!trimmed.isEmpty() && !trimmed.equals(needle)) {
            idx = body.indexOf(trimmed);
            if (idx >= 0) {
                return new Span(idx + 1, idx + 1 + trimmed.length());
            }
        }
        for (int len : new int[] {20, 12}) {
            if (trimmed.length() >= len) {
                idx = body.indexOf(trimmed.substring(0, len));
                if (idx >= 0) {
                    return new Span(idx + 1, idx + 1 + len);
                }
            }
        }
        return null;
    }

    /** 1 基半开区间。 */
    record Span(int start, int end) {}

    /** 片段 sha256（十六进制小写），与 {@code community_moderation_hit.snippet_hash CHAR(64)} 对齐。 */
    static String sha256Hex(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var sb = new StringBuilder(64);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必带算法；真缺了也不该让审核落库失败
            return null;
        }
    }

    /** 按列宽截断；null 安全（DB 列多为 NOT NULL DEFAULT ''）。 */
    static String cut(String text, int max) {
        return text == null ? "" : text.substring(0, Math.min(max, text.length()));
    }
}

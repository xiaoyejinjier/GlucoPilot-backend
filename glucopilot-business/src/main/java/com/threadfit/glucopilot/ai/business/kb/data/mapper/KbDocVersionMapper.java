package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDocVersion;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 版本行（{@code kb_doc_version}）：管道读状态/写计数，管理端走完整状态机。
 *
 * <h2>为什么状态流转都用条件 UPDATE</h2>
 * 「提交 → 审阅 → 发布」三个人可能同时在点。若先 {@code selectById} 再 {@code updateById}，
 * 两个请求都能读到 {@code IN_REVIEW} 于是都执行发布——结果是重复投递索引任务、重复写审计。
 * 所有流转都写成 {@code UPDATE ... WHERE review_state = '<期望值>'}，用影响行数判断是否抢到，
 * 抢不到就返回 409「状态已变化，请刷新」。
 */
@Mapper
    /**
     * <p>{@code kb_doc_version} 的数据访问，分成三组：</p>
     * <ul>
     *   <li>管道侧：{@code selectByDocAndVersion}（不含大字段 blocks_json）；</li>
     *   <li>管理端：{@code selectFull}（含 blocks_json）、{@code listByDoc}、{@code selectByContentHash}；</li>
     *   <li>状态流转：提交/驳回/打回/发布/下架，全部是带旧状态谓词的条件 UPDATE。</li>
     * </ul>
     * <p>另有检索侧的回源校验 {@code selectVisible}（PUBLISHED + 在有效期内 + 未删除），
     * 它是"治理在 MySQL、向量在 PG"不需要分布式事务的关键一环。</p>
     */
public interface KbDocVersionMapper extends BaseMapper<KbDocVersion> {

    /**
     * 按 (docId, docVersion) 取一行（管道用，不含大字段）。
     *
     * <p>用一条查询取回全部需要的字段（状态 + 有效期 + 解析修订号 + 原文位置），
     * 步⑤ 的回源校验也复用它——每批一次主键级查询（<1ms），换的是"下架必定生效"。
     */
    @Select("SELECT id, doc_id, doc_version, source_type, storage_key, file_type, content_hash, "
            + "chunk_count, token_count, review_state, effective_from, effective_to, parsed_revision, gmt_create "
            + "FROM kb_doc_version WHERE doc_id = #{docId} AND doc_version = #{docVersion}")
    KbDocVersion selectByDocAndVersion(@Param("docId") long docId, @Param("docVersion") int docVersion);

    /**
     * 管理端用的全列查询（含 {@code blocks_json}）。
     *
     * <p>与 {@link #selectByDocAndVersion} 分开：管道每批都查一次状态，不该顺手把上百 KB 的块序列
     * 拉进堆内存；而预览/编辑/发布需要它。
     */
    @Select("SELECT id, doc_id, doc_version, source_type, storage_key, file_type, file_size, content_hash, "
            + "chunk_count, token_count, review_state, submitted_by, submitted_at, reviewed_by, reviewed_at, "
            + "reject_note, published_at, effective_from, effective_to, app_version_label, parsed_revision, "
            + "parsed_at, parsed_by, edited, blocks_json, created_by, gmt_create "
            + "FROM kb_doc_version WHERE doc_id = #{docId} AND doc_version = #{docVersion}")
    KbDocVersion selectFull(@Param("docId") long docId, @Param("docVersion") int docVersion);

    /** 同文档的最大内容版本号；空文档返回 null。 */
    @Select("SELECT MAX(doc_version) FROM kb_doc_version WHERE doc_id = #{docId}")
    Integer selectMaxDocVersion(@Param("docId") long docId);

    /** 版本列表（不含 {@code blocks_json}）：详情页左侧的版本导航。 */
    @Select("SELECT id, doc_id, doc_version, source_type, file_type, file_size, chunk_count, token_count, "
            + "review_state, submitted_at, reviewed_at, published_at, parsed_revision, edited, gmt_create "
            + "FROM kb_doc_version WHERE doc_id = #{docId} ORDER BY doc_version DESC")
    List<KbDocVersion> listByDoc(@Param("docId") long docId);

    /**
     * 一次取回多个文档的全部版本（列表页用）。
     *
     * <p>列表页要给每行显示"最新版本状态与块数"，逐行查会变成 N+1（一页 20~100 行就是
     * 20~100 次往返）。这里一次取回，再按 {@code doc_id} 分组取最大 {@code doc_version}。
     * 仍然不选 {@code blocks_json}：列表不需要块序列。
     */
    @Select("<script>SELECT id, doc_id, doc_version, chunk_count, token_count, review_state, parsed_revision, "
            + "edited FROM kb_doc_version WHERE doc_id IN "
            + "<foreach item='id' collection='docIds' open='(' separator=',' close=')'>#{id}</foreach> "
            + "ORDER BY doc_id, doc_version DESC</script>")
    List<KbDocVersion> listByDocs(@Param("docIds") java.util.Collection<Long> docIds);
    /** 同一内容是否已存在（同文档同 sha256）：重复上传直接复用已有版本，不新建。 */
    @Select("SELECT id, doc_id, doc_version, review_state, parsed_revision, chunk_count, token_count "
            + "FROM kb_doc_version WHERE doc_id = #{docId} AND content_hash = #{contentHash} LIMIT 1")
    KbDocVersion selectByContentHash(@Param("docId") long docId, @Param("contentHash") String contentHash);

    /**
     * 写回解析结果（覆盖块序列并推进 {@code parsed_revision}）。
     *
     * <p>乐观锁：带上 {@code expectedRevision}，两个运营同时点"重新解析"只有一个生效。
     */
    @Update("UPDATE kb_doc_version SET blocks_json = #{blocksJson}, parsed_revision = parsed_revision + 1, "
            + "parsed_at = #{parsedAt}, parsed_by = #{parsedBy} "
            + "WHERE id = #{id} AND parsed_revision = #{expectedRevision}")
    int updateParseResult(@Param("id") long id,
                          @Param("blocksJson") String blocksJson,
                          @Param("parsedAt") LocalDateTime parsedAt,
                          @Param("parsedBy") Long parsedBy,
                          @Param("expectedRevision") int expectedRevision);

    /** 块级编辑生效：覆盖块序列、推进修订号、打上人工修订标记。 */
    @Update("UPDATE kb_doc_version SET blocks_json = #{blocksJson}, parsed_revision = parsed_revision + 1, "
            + "parsed_at = #{parsedAt}, parsed_by = #{parsedBy}, edited = 1 "
            + "WHERE id = #{id} AND parsed_revision = #{expectedRevision}")
    int updateBlocks(@Param("id") long id,
                     @Param("blocksJson") String blocksJson,
                     @Param("parsedAt") LocalDateTime parsedAt,
                     @Param("parsedBy") Long parsedBy,
                     @Param("expectedRevision") int expectedRevision);

    /** 索引完成后回写块数与 token 合计（版本详情页与后台列表都读这两列）。 */
    @Update("UPDATE kb_doc_version SET chunk_count = #{chunkCount}, token_count = #{tokenCount} "
            + "WHERE id = #{id}")
    int updateCounts(@Param("id") long id,
                     @Param("chunkCount") int chunkCount,
                     @Param("tokenCount") int tokenCount);

    /** DRAFT → IN_REVIEW；影响行数为 0 说明状态已被别人改过。 */
    @Update("UPDATE kb_doc_version SET review_state = 'IN_REVIEW', submitted_by = #{userId}, "
            + "submitted_at = #{now}, reject_note = NULL "
            + "WHERE id = #{id} AND review_state = 'DRAFT'")
    int markSubmitted(@Param("id") long id,
                      @Param("userId") Long userId,
                      @Param("now") LocalDateTime now);

    /** IN_REVIEW → DRAFT（审阅人驳回，带驳回意见）。 */
    @Update("UPDATE kb_doc_version SET review_state = 'DRAFT', reviewed_by = #{userId}, "
            + "reviewed_at = #{now}, reject_note = #{note} "
            + "WHERE id = #{id} AND review_state = 'IN_REVIEW'")
    int markRejected(@Param("id") long id,
                     @Param("userId") Long userId,
                     @Param("now") LocalDateTime now,
                     @Param("note") String note);

    /** IN_REVIEW → DRAFT，不带驳回意见（内容被编辑后自动打回）。 */
    @Update("UPDATE kb_doc_version SET review_state = 'DRAFT' "
            + "WHERE id = #{id} AND review_state = 'IN_REVIEW'")
    int demoteToDraft(@Param("id") long id);

    /**
     * IN_REVIEW → PUBLISHED。
     *
     * <p>同时清空 {@code reject_note}：上一次的驳回意见留在发布行上会误导后来人。
     * {@code published_at} 是 {@code chk_kbdv_state} 的必填项（PUBLISHED 必须有发布时间）。
     */
    @Update("UPDATE kb_doc_version SET review_state = 'PUBLISHED', reviewed_by = #{userId}, "
            + "reviewed_at = #{now}, published_at = #{now}, reject_note = NULL, "
            + "effective_from = IFNULL(effective_from, #{now}) "
            + "WHERE id = #{id} AND review_state = 'IN_REVIEW'")
    int markPublished(@Param("id") long id,
                      @Param("userId") Long userId,
                      @Param("now") LocalDateTime now);

    /** PUBLISHED → ARCHIVED（下架），只对指定版本生效；单版本下架用不到整篇口径时可单独调用。 */
    @Update("UPDATE kb_doc_version SET review_state = 'ARCHIVED', effective_to = #{now} "
            + "WHERE id = #{id} AND review_state = 'PUBLISHED'")
    int markArchived(@Param("id") long id, @Param("now") LocalDateTime now);

    /**
     * 整篇下架：把该文档所有 {@code PUBLISHED} 版本一次性置 {@code ARCHIVED}。
     *
     * <p><b>为什么是"整篇"而不是"当前版本"</b>：产品口径下架＝这篇内容不该再被检索到，
     * 旧版本同样不该顶上来（旧版本往往是用户要求撤下的那批说法）。只下架当前版本时，
     * 若库里还残留更早的 PUBLISHED 版本（例如上一次退役失败），可见性查询会把它顶上来，
     * 变成"下架了却还能搜到"。</p>
     *
     * <p>幂等：{@code WHERE review_state = 'PUBLISHED'} 保证重复执行只会命中还没下架的。</p>
     *
     * @param docId 文档 ID
     * @param now   下架时刻，同时作为各版本的 {@code effective_to}
     * @return 被下架的版本数；0 表示没有可下架的版本（并发下架或状态已变）
     */
    @Update("UPDATE kb_doc_version SET review_state = 'ARCHIVED', effective_to = #{now} "
            + "WHERE doc_id = #{docId} AND review_state = 'PUBLISHED'")
    int archiveAllPublished(@Param("docId") long docId, @Param("now") LocalDateTime now);

    /**
     * 该文档当前所有 {@code PUBLISHED} 的版本号（下架前取，用于逐个清理向量）。
     *
     * @param docId 文档 ID
     * @return 版本号列表，按版本升序；空列表表示当前没有已发布版本
     */
    @Select("SELECT doc_version FROM kb_doc_version WHERE doc_id = #{docId} AND review_state = 'PUBLISHED' "
            + "ORDER BY doc_version")
    List<Integer> selectPublishedVersions(@Param("docId") long docId);

    /**
     * 新版本索引完成后，把同一文档下更旧的已发布版本退役（ARCHIVED + 有效期终点钉为 {@code now}）。
     *
     * <p>为什么必须由索引任务来调，而不是在"审阅通过"里顺手做：审阅通过时新版本还没有块，
     * 若那时就退役旧版本，检索会出现"新版本未就绪、旧版本已退役"的空窗。索引任务走到这一步时，
     * 新版本已经全篇 READY（调用方保证），退役的下一刻检索就能无隙切到新版本。</p>
     *
     * <p>幂等：{@code WHERE review_state = 'PUBLISHED'} 保证重复执行只会命中还没退役的那些。
     *
     * @param docId      文档 ID
     * @param docVersion 刚刚索引完成的新版本号（不小于它的版本不动）
     * @param now        退役时刻，同时作为旧版本的 {@code effective_to}
     * @return 被退役的版本数
     */
    @Update("<script>UPDATE kb_doc_version SET review_state = 'ARCHIVED', effective_to = #{now} "
            + "WHERE doc_id = #{docId} AND doc_version &lt; #{docVersion} AND review_state = 'PUBLISHED'</script>")
    int archiveOlderPublished(@Param("docId") long docId, @Param("docVersion") int docVersion,
                              @Param("now") LocalDateTime now);

    /**
     * 文档类别（MEDICAL / PRODUCT）——PG 侧 {@code kb_chunk_vec.category} 的 CHECK 只认这两个值。
     *
     * <p>管道在步⑤ 组装 {@code KbVector} 时需要它；管理端现在有 {@code KbDocMapper} 了，
     * 但这条留着不动：管道不该为了一个类别去依赖整个文档实体。
     */
    @Select("SELECT category FROM kb_doc WHERE id = #{docId}")
    String selectCategory(@Param("docId") long docId);

    /**
     * 回源校验：这批（文档, 版本）里现在还有哪些是"可检索"的。
     *
     * <p>这是「治理在 MySQL、检索在 PG」这套方案里替代分布式事务的那一手：PG 里的向量是派生副本，
     * 可能比 MySQL 的状态慢一拍（发布补索引失败、下架清场失败）。所以检索拿到候选 id 后，
     * <b>必须</b>回 MySQL 问一次"这个版本现在还能不能被检索"，只认这里的答案：
     * <ul>
     *   <li>{@code review_state = 'PUBLISHED'}——草稿、待审、已归档一律不可检索；</li>
     *   <li>在有效期内（{@code effective_from <= now < effective_to}，空表示不限）；</li>
     *   <li>文档本身没被逻辑删除；</li>
     *   <li><b>受众是 {@code USER} 或 {@code BOTH}</b>——面向医生的指南原文不能进用户对话的检索池，
     *       否则模型会把「A 级证据支持……」原样引用给患者，那是对象错位。这个条件写死在 SQL 里、
     *       不给调用方传参：它是安全边界，不是业务选项。</li>
     * </ul>
     *
     * <p>一次 {@code IN} 查询（候选 ≤20 个文档，主键级），代价 <1ms，换来"下架必定生效"。
     *
     * <p><b>一个文档只认一个版本，且只认"落定"的版本</b>：{@code rn = 1} 是在
     * <b>已落定的版本集合</b>上取的（{@code NOT EXISTS} 挡掉还有 PENDING 块的版本），不是在所有
     * 已发布版本上取的。这一条决定了"上传新版本"的切换语义：
     * <ul>
     *   <li>新版本发布后开始切块/嵌入，块是 PENDING → 新版不落定 → {@code rn = 1} 仍是旧版，
     *       检索无缝继续；</li>
     *   <li>最后一批块落定，新版进集合且版本号更大 → 下一次查询自然切过去，不需要任何切换事务；</li>
     *   <li>旧版随后由索引任务退役（{@link #archiveOlderPublished}），两代并存的窗口就此关闭。</li>
     * </ul>
     *
     * <p><b>为什么是"没有 PENDING"而不是"全部 READY"</b>：{@code FAILED} 是"落定但失败"，
     * 词法召回复用同一批块，失败的块照样能被检索到，不该因为个别块失败就让整篇消失；
     * 而 {@code PENDING} 是"正在写"，这时返回它才真的会半发布。零块版本也不额外排除：
     * 它召回为空，挡它反而会造成"发布瞬间新旧都不可见"的空窗。
     */
    @Select("<script>"
            + "SELECT t.docId AS docId, t.docVersion AS docVersion, t.category AS category, t.title AS title, "
            + "t.appVersionLabel AS appVersionLabel FROM ("
            + "SELECT v.doc_id AS docId, v.doc_version AS docVersion, d.category AS category, d.title AS title, "
            + "v.app_version_label AS appVersionLabel, "
            + "ROW_NUMBER() OVER (PARTITION BY v.doc_id ORDER BY v.doc_version DESC) AS rn "
            + "FROM kb_doc_version v JOIN kb_doc d ON d.id = v.doc_id "
            + "WHERE v.doc_id IN "
            + "<foreach collection='docIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "AND v.review_state = 'PUBLISHED' AND d.is_deleted = 0 "
            + "AND d.audience IN ('USER','BOTH') "
            + "AND (v.effective_from IS NULL OR v.effective_from &lt;= #{now}) "
            + "AND (v.effective_to IS NULL OR v.effective_to &gt; #{now}) "
            + "AND NOT EXISTS (SELECT 1 FROM kb_chunk c WHERE c.doc_id = v.doc_id AND c.doc_version = v.doc_version "
            + "AND c.chunk_state = 'ACTIVE' AND c.vector_state = 'PENDING') "
            + ") t WHERE t.rn = 1</script>")
    List<KbVisibleVersionRow> selectVisible(@Param("docIds") java.util.Collection<Long> docIds,
                                            @Param("now") LocalDateTime now);

    /**
     * 同 {@link #selectVisible}，但受众由调用方指定：用户对话传 USER，医生门户传 DOCTOR。
     *
     * <p>为什么不复用一条 SQL 加个参数：受众语义是「这一侧要看到哪些」，
     * 让每个调用点显式写出自己的口径（USER → ('USER','BOTH')，DOCTOR → ('DOCTOR','BOTH')），
     * 比在 SQL 里做 DEFAULT 更难被误用——医生侧漏掉 BOTH 会让人以为"库里有却搜不到"。</p>
     *
     * <p>版本收敛与"整篇就绪"两条约束与 {@link #selectVisible} 完全一致，两处必须同改。
     */
    @Select("<script>"
            + "SELECT t.docId AS docId, t.docVersion AS docVersion, t.category AS category, t.title AS title, "
            + "t.appVersionLabel AS appVersionLabel FROM ("
            + "SELECT v.doc_id AS docId, v.doc_version AS docVersion, d.category AS category, d.title AS title, "
            + "v.app_version_label AS appVersionLabel, "
            + "ROW_NUMBER() OVER (PARTITION BY v.doc_id ORDER BY v.doc_version DESC) AS rn "
            + "FROM kb_doc_version v JOIN kb_doc d ON d.id = v.doc_id "
            + "WHERE v.doc_id IN "
            + "<foreach collection='docIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "AND v.review_state = 'PUBLISHED' AND d.is_deleted = 0 "
            + "AND d.audience IN "
            + "<foreach collection='audiences' item='a' open='(' separator=',' close=')'>#{a}</foreach> "
            + "AND (v.effective_from IS NULL OR v.effective_from &lt;= #{now}) "
            + "AND (v.effective_to IS NULL OR v.effective_to &gt; #{now}) "
            + "AND NOT EXISTS (SELECT 1 FROM kb_chunk c WHERE c.doc_id = v.doc_id AND c.doc_version = v.doc_version "
            + "AND c.chunk_state = 'ACTIVE' AND c.vector_state = 'PENDING') "
            + ") t WHERE t.rn = 1</script>")
    List<KbVisibleVersionRow> selectVisibleForAudience(
            @Param("docIds") java.util.Collection<Long> docIds,
            @Param("now") LocalDateTime now,
            @Param("audiences") java.util.Collection<String> audiences);

    /**
     * 待审队列：所有 {@code IN_REVIEW} 的版本，按提交时间正序（先交的先审）。
     *
     * <p>{@code excludeSubmitter} 用来把「我自己提交的」挡在外面——同一个人既提交又通过，
     * 审计上等于没有复核。这个条件放在 SQL 而不是内存里过滤，是因为队列要分页：
     * 内存过滤会让"第 2 页"的内容随提交人变化而漂移。
     *
     * <p>一次 JOIN 取回文档编码与标题：队列页要给医生看"这是哪篇文档"，
     * 逐行再查一次就是 N+1。
     */
    @Select("<script>SELECT v.doc_id AS docId, v.doc_version AS docVersion, v.submitted_by AS submittedBy, "
            + "v.submitted_at AS submittedAt, v.file_type AS fileType, v.chunk_count AS chunkCount, "
            + "d.doc_code AS docCode, d.title AS title, d.risk_level AS riskLevel, "
            + "u.nick_name AS submittedByName "
            + "FROM kb_doc_version v JOIN kb_doc d ON d.id = v.doc_id "
            + "LEFT JOIN sys_user u ON u.user_id = v.submitted_by "
            + "WHERE v.review_state = 'IN_REVIEW' AND d.is_deleted = 0 "
            + "<if test='excludeSubmitter != null'>AND (v.submitted_by IS NULL OR v.submitted_by &lt;&gt; #{excludeSubmitter}) </if>"
            + "ORDER BY v.submitted_at ASC, v.id ASC LIMIT #{limit} OFFSET #{offset}</script>")
    List<KbPendingReviewRow> listPendingReviews(@Param("excludeSubmitter") Long excludeSubmitter,
                                                @Param("limit") int limit,
                                                @Param("offset") long offset);

    /** 待审队列总数（与 {@link #listPendingReviews} 同一套条件，否则分页会算出负页码）。 */
    @Select("<script>SELECT COUNT(*) FROM kb_doc_version v JOIN kb_doc d ON d.id = v.doc_id "
            + "WHERE v.review_state = 'IN_REVIEW' AND d.is_deleted = 0 "
            + "<if test='excludeSubmitter != null'>AND (v.submitted_by IS NULL OR v.submitted_by &lt;&gt; #{excludeSubmitter}) </if>"
            + "</script>")
    long countPendingReviews(@Param("excludeSubmitter") Long excludeSubmitter);
}

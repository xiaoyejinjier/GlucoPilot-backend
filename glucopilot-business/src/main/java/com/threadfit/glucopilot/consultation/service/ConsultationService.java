package com.threadfit.glucopilot.consultation.service;

import com.threadfit.glucopilot.common.api.*;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.util.JsonUtils;
import com.threadfit.glucopilot.ai.business.consultsum.ConsultSummaryPort;
import com.threadfit.glucopilot.ai.business.consultsum.mq.ConsultSummaryJobs;
import com.threadfit.glucopilot.consultation.dto.ConsultationConversationDtos.*;
import com.threadfit.glucopilot.consultation.dto.ConsultationDtos.*;
import com.threadfit.glucopilot.consultation.entity.*;
import com.threadfit.glucopilot.consultation.mapper.ConsultationMapper;
import com.threadfit.glucopilot.consultation.mapper.ConsultationSummaryMapper;
import com.threadfit.glucopilot.payment.mapper.SandboxPaymentMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

/** 问诊业务服务，负责医生资质、求助发布与接诊、问诊单访问以及钱包支付。 修改、接诊和删除共用求助行锁及版本校验；资金变动在事务内完成并保留流水。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ConsultationService {
    private final ConsultationMapper mapper;
    private final SandboxPaymentMapper wallets;
    private final ConsultSummaryPort summaryPort;
    private final ConsultSummaryJobs summaryJobs;
    private final ConsultationSummaryMapper summaryMapper;
    private final JsonUtils jsonUtils;

    /** 返回当前问诊能力及费用配置，金额单位为分。 */
    public Capabilities capabilities() {
        return new Capabilities("ACTIVE", true, true, true, 100, "CNY", "WALLET_SANDBOX");
    }

    /** 返回可选的启用分类，供发布与筛选界面复用。 */
    public List<ConsultationTopic> topics() {
        return mapper.topics();
    }

    /** 只允许启用的字典编码，客户端不能自行创建分类。 */
    private String topicFilter(String topic) {
        if (topic == null || topic.isBlank()) {
            return null;
        }
        if (!topic.matches("[A-Z][A-Z0-9_]{0,15}") || mapper.enabledTopic(topic) != 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "问题分类已停用或不存在，请重新选择");
        }
        return topic;
    }

    /** 读取当前用户提交的医生资质及审核状态。 */
    public DoctorProfile doctor(long user) {
        return mapper.doctor(user);
    }

    /** 阅读与审核共享医生行锁，旧页面不能把之后的新审核结果标为已读。 */
    @Transactional
    public void readDoctorReview(long user, ReadDoctorReview request) {
        requireActiveUser(user);
        var current = mapper.lockDoctor(user);
        if (current == null
                || current.getReviewedAt() == null
                || !Set.of("APPROVED", "REJECTED", "DISABLED").contains(current.getStatus())) {
            throw new BizException(ErrorCode.NOT_FOUND, "审核结果不存在或已更新");
        }
        if (request == null
                || request.version() == null
                || request.version() != current.getVersion()) {
            throw new BizException(ErrorCode.CONFLICT, "审核结果已更新，请刷新后查看");
        }
        mapper.readDoctorReview(user, current.getVersion());
    }

    @Transactional
    public DoctorProfile apply(long user, DoctorApplication request) {
        requireActiveUser(user);
        var form =
                new DoctorApplication(
                        text(request.realName()),
                        text(request.hospital()),
                        text(request.specialty()),
                        text(request.licenseNumber()),
                        text(request.qualificationNote()));
        var previous = mapper.lockDoctor(user);
        if (previous == null) {
            mapper.insertDoctor(user, form);
        } else if (mapper.updateDoctor(user, form) != 1) {
            throw new BizException(ErrorCode.CONFLICT, "当前医生身份不能重新提交申请，请联系管理员");
        }
        return mapper.doctor(user);
    }

    public PageResult<DoctorProfile> doctors(String status, PageQuery page) {
        checkPage(page);
        String filter = filter(status, Set.of("PENDING", "APPROVED", "REJECTED", "DISABLED"));
        return PageResult.of(
                page.getPageNum(),
                page.getPageSize(),
                mapper.doctorCount(filter),
                mapper.doctors(filter, page.getPageSize(), page.offset()));
    }

    @Transactional
    public DoctorProfile review(long ops, long user, DoctorReview form) {
        if (mapper.lockDoctor(user) == null) {
            throw missing();
        }
        var reviewed = new DoctorReview(form.status(), text(form.reviewNote()), form.version());
        if (mapper.review(user, ops, reviewed) != 1) {
            throw new BizException(ErrorCode.CONFLICT, "医生申请已更新，请刷新后审核");
        }
        return mapper.doctor(user);
    }

    public PageResult<CaseView> list(
            long viewer, boolean mine, boolean assigned, String topic, PageQuery page) {
        return list(viewer, mine, assigned, false, topic, page);
    }

    public PageResult<CaseView> list(
            long viewer,
            boolean mine,
            boolean assigned,
            boolean hideMine,
            String topic,
            PageQuery page) {
        return list(viewer, mine, assigned, hideMine, false, topic, page);
    }

    public PageResult<CaseView> list(
            long viewer,
            boolean mine,
            boolean assigned,
            boolean hideMine,
            boolean unclaimedOnly,
            String topic,
            PageQuery page) {
        return list(viewer, mine, assigned, hideMine, unclaimedOnly, null, topic, page);
    }

    public PageResult<CaseView> list(
            long viewer,
            boolean mine,
            boolean assigned,
            boolean hideMine,
            boolean unclaimedOnly,
            String status,
            String topic,
            PageQuery page) {
        checkPage(page);
        String filter = topicFilter(topic);
        String state = filter(status, Set.of("WAITING", "IN_PROGRESS", "REPORT_READY", "CLOSED"));
        var doctor = mapper.doctor(viewer);
        if (assigned && !approved(doctor)) {
            throw new BizException(ErrorCode.FORBIDDEN, "请先完成医生身份审核");
        }
        if (unclaimedOnly && !approved(doctor)) {
            throw new BizException(ErrorCode.FORBIDDEN, "请先完成医生身份审核");
        }
        if (unclaimedOnly && (mine || assigned)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "未接诊筛选仅用于求助广场");
        }
        if (unclaimedOnly && state != null && !"WAITING".equals(state)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "未接诊筛选不能与其他状态同时使用");
        }
        boolean excludeSelf = hideMine && !mine && !assigned;
        var rows =
                mapper.list(
                        viewer,
                        mine,
                        assigned,
                        excludeSelf,
                        unclaimedOnly,
                        state,
                        filter,
                        page.getPageSize(),
                        page.offset());
        var items = rows.stream().map(row -> view(viewer, row, doctor, null, false)).toList();
        return PageResult.of(
                page.getPageNum(),
                page.getPageSize(),
                mapper.count(viewer, mine, assigned, excludeSelf, unclaimedOnly, state, filter),
                items);
    }

    /** 读取求助详情，正文及问诊单按当前用户与患者、医生的关系裁剪。 */
    public CaseView detail(long viewer, long id) {
        return detailInternal(viewer, id, true);
    }

    /**
     * 与 {@link #detail} 相同，但不触发摘要兜底补投。
     *
     * <p>出报告这条路径已经在写报告时同步落了摘要 PENDING 行并投递了任务（真正的发送由
     * {@code JobPublisher} 检测到事务后自行延后到提交后），若这里再走一遍兜底补投，会在
     * 「事务尚未提交」时又发一次：同一份报告被投递两次、调两次模型、版本号凭空 +1。</p>
     */
    private CaseView detailNoFallback(long viewer, long id) {
        return detailInternal(viewer, id, false);
    }

    private CaseView detailInternal(long viewer, long id, boolean ensureSummary) {
        var row = mapper.find(id);
        if (row == null) {
            throw missing();
        }
        var report = mapper.reportByCase(id);
        if (ensureSummary && report != null) {
            ensureSummaryQueued(id);
        }
        return view(viewer, row, mapper.doctor(viewer), report, true);
    }

    /** 管理端按状态和标题/昵称分页；角色权限由独立管理Controller校验。 */
    public PageResult<ConsultationRow> adminCases(String status, String keyword, PageQuery page) {
        checkPage(page);
        String state = filter(status, Set.of("WAITING", "IN_PROGRESS", "REPORT_READY", "CLOSED"));
        String query = keyword == null || keyword.isBlank() ? null : keyword.strip();
        if (query != null && query.length() > 80) {
            throw new BizException(ErrorCode.BAD_REQUEST);
        }
        return PageResult.of(
                page.getPageNum(),
                page.getPageSize(),
                mapper.adminCount(state, query),
                mapper.adminList(state, query, page.getPageSize(), page.offset()));
    }

    /** 管理端完整求助信息；不解锁或修改医生问诊单。 */
    public AdminCaseDetail adminCase(long id) {
        var row = mapper.find(id);
        if (row == null) {
            throw missing();
        }
        return new AdminCaseDetail(row, mapper.imageIds(id));
    }

    /** 本人编辑与接诊共享行锁，版本冲突时整笔事务回滚。 */
    @Transactional
    public CaseView edit(long user, long id, EditRequest request) {
        editRequest(user, false, id, request);
        return detail(user, id);
    }

    /** 管理员编辑同样遵守待接诊和版本限制。 */
    @Transactional
    public AdminCaseDetail adminEdit(long ops, long id, EditRequest request) {
        editRequest(ops, true, id, request);
        return adminCase(id);
    }

    /** 校验完整草稿及图片归属后统一更新，客户端无法改变患者、医生或状态。 */
    private void editRequest(long actor, boolean admin, long id, EditRequest request) {
        var row = editable(actor, admin, id, request.version());
        var form =
                new EditRequest(
                        text(request.title()),
                        request.topic(),
                        text(request.symptoms()),
                        optional(request.glucoseNote()),
                        optional(request.medicationNote()),
                        request.anonymous(),
                        imageIds(request.imageMediaIds()),
                        request.version());
        if (form.title().length() < 4
                || form.symptoms().length() < 10
                || topicFilter(form.topic()) == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请补充完整标题、问题描述和分类");
        }
        for (long media : form.imageMediaIds()) {
            if (mapper.ownedImage(row.getPatientId(), media) != 1) {
                throw new BizException(ErrorCode.BAD_REQUEST, "问诊图片不存在或不属于求助本人");
            }
        }
        if (mapper.editCase(id, form) != 1) {
            throw conflict();
        }
        mapper.unlinkImages(id);
        int sort = 0;
        for (long media : form.imageMediaIds()) {
            mapper.linkImage(id, media, sort++);
        }
        mapper.recordChange(id, actor, admin ? "ADMIN" : "USER", "EDIT", row.getVersion() + 1);
    }

    /** 软删除只移除求助展示，不删除媒体对象、问诊单或账本。 */
    @Transactional
    public void delete(long user, long id, DeleteRequest request) {
        deleteRequest(user, false, id, request);
    }

    /** 管理员可软删除各状态求助，保留接诊、问诊单和资金记录；入口须有管理员管理权限。 */
    @Transactional
    public void adminDelete(long ops, long id, DeleteRequest request) {
        deleteRequest(ops, true, id, request);
    }

    /** 删除状态和操作记录在同一事务提交，失败时全部回滚。 */
    private void deleteRequest(long actor, boolean admin, long id, DeleteRequest request) {
        ConsultationRow row;
        if (admin) {
            // 管理员仅放开状态限制，仍与接诊、出单共享行锁并校验展示版本。
            row = mapper.lockCase(id);
            if (row == null || row.isDeleted()) {
                throw missing();
            }
            if (request.version() == null || request.version() != row.getVersion()) {
                throw conflict();
            }
        } else {
            row = editable(actor, false, id, request.version());
        }
        int changed =
                admin
                        ? mapper.adminDeleteCase(id, row.getVersion())
                        : mapper.deleteCase(id, row.getVersion());
        if (changed != 1) {
            throw conflict();
        }
        mapper.recordChange(id, actor, admin ? "ADMIN" : "USER", "DELETE", row.getVersion() + 1);
    }

    /** 先锁问诊，再检查归属、状态和版本，避免校验完成后被医生接诊。 */
    private ConsultationRow editable(long actor, boolean admin, long id, Long version) {
        var row = mapper.lockCase(id);
        if (row == null || row.isDeleted() || (!admin && row.getPatientId() != actor)) {
            throw missing();
        }
        if (!admin) {
            requireActiveUser(actor);
        }
        if (!"WAITING".equals(row.getStatus())
                || row.getDoctorUserId() != null
                || mapper.reportByCase(id) != null) {
            throw new BizException(ErrorCode.CONFLICT, "问诊已被接诊，不能修改或删除，请刷新查看");
        }
        if (version == null || version != row.getVersion()) {
            throw conflict();
        }
        return row;
    }

    @Transactional
    public CaseView publish(long user, PublishRequest request) {
        requireActiveUser(user);
        var form =
                new PublishRequest(
                        text(request.title()),
                        request.topic(),
                        text(request.symptoms()),
                        optional(request.glucoseNote()),
                        optional(request.medicationNote()),
                        request.anonymous(),
                        request.clientRequestId(),
                        imageIds(request.imageMediaIds()));
        if (form.title().length() < 4 || form.symptoms().length() < 10) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请补充完整标题和问题描述");
        }
        var previous = mapper.request(user, form.clientRequestId());
        if (previous != null) {
            if (!sameCase(previous, form)
                    || !mapper.imageIds(previous.getId()).equals(form.imageMediaIds())) {
                throw conflict();
            }
            return detail(user, previous.getId());
        }
        // 旧请求可幂等重试；只有新发布需要校验分类当前是否启用。
        if (topicFilter(form.topic()) == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请选择问题分类");
        }
        mapper.insertCase(user, form);
        long id = mapper.request(user, form.clientRequestId()).getId();
        int sort = 0;
        for (long media : form.imageMediaIds()) {
            if (mapper.ownedImage(user, media) != 1) {
                throw new BizException(ErrorCode.BAD_REQUEST, "问诊图片不存在或不属于当前用户");
            }
            mapper.linkImage(id, media, sort++);
        }
        return detail(user, id);
    }

    private List<Long> imageIds(List<Long> ids) {
        if (ids == null) {
            return List.of();
        }
        if (ids.size() > 6
                || ids.stream().anyMatch(id -> id == null || id < 1)
                || new HashSet<>(ids).size() != ids.size()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "最多添加6张有效图片，不能重复");
        }
        return List.copyOf(ids);
    }

    public List<Photo> images(long viewer, long id) {
        if (!detail(viewer, id).detailsVisible()) {
            throw missing();
        }
        return mapper.imageIds(id).stream()
                .map(media -> new Photo(media, "/api/v1/consultations/" + id + "/images/" + media))
                .toList();
    }

    public Messages messages(long viewer, long id, Long after, Long before, int limit) {
        var row = conversation(viewer, id, false);
        if (limit < 1
                || limit > 50
                || (after != null && after < 1)
                || (before != null && before < 1)
                || (after != null && before != null)) {
            throw new BizException(ErrorCode.BAD_REQUEST);
        }
        var records = new ArrayList<>(mapper.messages(id, after, before, limit + 1));
        boolean more = records.size() > limit;
        if (more) {
            records.removeLast();
        }
        if (after == null) {
            Collections.reverse(records);
        }
        records.forEach(message -> message.setMine(message.getSenderId() == viewer));
        return new Messages(
                records,
                more,
                records.isEmpty() ? null : records.getFirst().getId(),
                records.isEmpty() ? after : records.getLast().getId(),
                !"CLOSED".equals(row.getStatus()));
    }

    @Transactional
    public ConsultationMessage sendMessage(long viewer, long id, Send request) {
        var row = conversation(viewer, id, true);
        var form = new Send(text(request.content()), request.clientRequestId());
        if (form.content().length() > 2000
                || form.clientRequestId() == null
                || !form.clientRequestId().matches("[A-Za-z0-9_-]{8,64}")) {
            throw new BizException(ErrorCode.BAD_REQUEST);
        }
        var previous = mapper.messageRequest(viewer, form.clientRequestId());
        if (previous != null) {
            return sameMessage(previous, id, form, viewer);
        }
        if ("CLOSED".equals(row.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "问诊已结束，不能继续发送");
        }
        try {
            mapper.insertMessage(
                    id, viewer, row.getPatientId() == viewer ? "PATIENT" : "DOCTOR", form);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            /* 唯一键兜底；下方核对原消息。 */
        }
        return sameMessage(mapper.messageRequest(viewer, form.clientRequestId()), id, form, viewer);
    }

    private ConsultationMessage sameMessage(
            ConsultationMessage message, long id, Send form, long viewer) {
        if (message == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR);
        }
        if (message.getConsultationId() != id || !message.getContent().equals(form.content())) {
            throw conflict();
        }
        message.setMine(message.getSenderId() == viewer);
        return message;
    }

    private ConsultationRow conversation(long viewer, long id, boolean lock) {
        var row = lock ? mapper.lockCase(id) : mapper.find(id);
        if (row == null
                || mapper.find(id) == null
                || "WAITING".equals(row.getStatus())
                || !detail(viewer, id).detailsVisible()) {
            throw missing();
        }
        if (lock) {
            requireActiveUser(viewer);
        }
        return row;
    }

    @Transactional
    public CaseView claim(long doctor, long id) {
        var row = mapper.lockCase(id);
        if (row == null || mapper.find(id) == null) {
            throw missing();
        }
        if (row.getPatientId() == doctor) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不能接诊自己的求助");
        }
        if (wallets.lockActivatedUser(doctor) == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请先开通钱包以接收问诊费用");
        }
        requireDoctor(doctor);
        if (Objects.equals(row.getDoctorUserId(), doctor)) {
            return detail(doctor, id);
        }
        if (mapper.claim(id, doctor) != 1) {
            throw new BizException(ErrorCode.CONFLICT, "该求助已被接诊，请刷新");
        }
        return detail(doctor, id);
    }

    @Transactional
    public CaseView report(long doctor, long id, ReportRequest request) {
        var row = mapper.lockCase(id);
        if (row == null || mapper.find(id) == null) {
            throw missing();
        }
        requireActiveUser(doctor);
        var profile = requireDoctor(doctor);
        if (!Objects.equals(row.getDoctorUserId(), doctor)) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        var form =
                new ReportRequest(
                        text(request.assessment()),
                        text(request.medicationAdvice()),
                        text(request.followUpAdvice()),
                        request.clientRequestId());
        var previous = mapper.reportRequest(doctor, form.clientRequestId());
        if (previous != null) {
            if (previous.getConsultationId() != id || !sameReport(previous, form)) {
                throw conflict();
            }
            return detail(doctor, id);
        }
        if (!"IN_PROGRESS".equals(row.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "该问诊单已出具或已结束");
        }
        mapper.insertReport(id, profile, form);
        if (mapper.complete(id, doctor) != 1) {
            throw conflict();
        }
        // 报告与摘要 PENDING 行同一事务落库；真正的「提交后再发」交给 JobPublisher——它检测到当前有事务，
        // 会自己注册 afterCommit 在提交后再投递，保证工人读库时报告已可见。这里不能手动再包一层 afterCommit：
        // JobPublisher 在 afterCommit 执行期间仍认为「同步活动未结束」，会再注册一个永远不会触发的内层
        // afterCommit，导致消息被静默丢弃（此前 PENDING 卡死的根因）。投递失败也不回滚报告（详情兜底会再试）。
        summaryPort.requestPending(id);
        summaryJobs.publish(id, "report");
        return detailNoFallback(doctor, id);
    }

    public ReportView reportDetail(long viewer, long id) {
        var report = mapper.report(id);
        if (report == null) {
            throw missing();
        }
        var row = mapper.find(report.getConsultationId());
        if (row == null
                || (row.getPatientId() != viewer
                        && !Objects.equals(row.getDoctorUserId(), viewer))) {
            throw missing();
        }
        ensureSummaryQueued(report.getConsultationId());
        return reportView(viewer, row, mapper.doctor(viewer), report);
    }

    /**
     * 读取问诊结果的 AI 摘要（病例分析）。可见范围＝本人 + 接诊医生，其余一律 404（不泄露存在性）。
     *
     * <p>还没有摘要行时返回 {@code status=PENDING} 的占位（前端据此显示「生成中」）；
     * FAILED 时只回状态与失败原因，内容字段为空；READY 时才解析并回全部结构化字段。
     * 这里不触发补投——补投只在「打开详情/报告」这类主动动作里做，读摘要本身不产生副作用。</p>
     */
    public SummaryView summary(long viewer, long id) {
        var row = mapper.find(id);
        if (row == null) {
            throw missing();
        }
        boolean patient = row.getPatientId() == viewer;
        boolean assigned =
                Objects.equals(row.getDoctorUserId(), viewer) && approved(mapper.doctor(viewer));
        if (!patient && !assigned) {
            throw missing();
        }
        var summary = summaryMapper.selectByConsultationId(id);
        if (summary == null) {
            return new SummaryView(
                    id, "PENDING", null, null, null,
                    List.of(), List.of(), null, List.of(), Map.of(),
                    null, null, null, null);
        }
        if (!"READY".equals(summary.getStatus())) {
            return new SummaryView(
                    id, summary.getStatus(), summary.getFailureReason(), null, null,
                    List.of(), List.of(), null, List.of(), Map.of(),
                    null, null, null, summary.getUpdatedAt());
        }
        return new SummaryView(
                id,
                "READY",
                null,
                summary.getChiefComplaint(),
                summary.getAssessmentDigest(),
                medicationActions(summary.getMedicationActionsJson()),
                lifestyleActions(summary.getLifestyleActionsJson()),
                summary.getFollowUp(),
                redFlags(summary.getRedFlagsJson()),
                dataSnapshot(summary.getDataSnapshotJson()),
                summary.getSummaryText(),
                summary.getAiModel(),
                summary.getAiPromptVer(),
                summary.getUpdatedAt());
    }

    /** 用药调整 JSON 解析成强类型列表；解析失败降级为空列表（摘要展示不能把详情接口拖垮）。 */
    private List<MedicationAction> medicationActions(String json) {
        if (json == null || json.isBlank() || "[]".equals(json.strip())) {
            return List.of();
        }
        try {
            MedicationAction[] arr = jsonUtils.fromJson(json, MedicationAction[].class);
            return arr == null ? List.of() : List.of(arr);
        } catch (RuntimeException e) {
            log.warn("问诊摘要用药调整 JSON 解析失败，按空列表展示：{}", e.getMessage());
            return List.of();
        }
    }

    /** 生活方式建议 JSON 解析；解析失败降级为空列表。 */
    private List<LifestyleAction> lifestyleActions(String json) {
        if (json == null || json.isBlank() || "[]".equals(json.strip())) {
            return List.of();
        }
        try {
            LifestyleAction[] arr = jsonUtils.fromJson(json, LifestyleAction[].class);
            return arr == null ? List.of() : List.of(arr);
        } catch (RuntimeException e) {
            log.warn("问诊摘要生活方式建议 JSON 解析失败，按空列表展示：{}", e.getMessage());
            return List.of();
        }
    }

    /** 警惕信号 JSON 解析成字符串列表；解析失败降级为空列表。 */
    private List<String> redFlags(String json) {
        if (json == null || json.isBlank() || "[]".equals(json.strip())) {
            return List.of();
        }
        try {
            String[] arr = jsonUtils.fromJson(json, String[].class);
            return arr == null ? List.of() : List.of(arr);
        } catch (RuntimeException e) {
            log.warn("问诊摘要警惕信号 JSON 解析失败，按空列表展示：{}", e.getMessage());
            return List.of();
        }
    }

    /** 健康数据快照解析成 Map；'{}' 或无值返回空 Map。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> dataSnapshot(String json) {
        if (json == null || json.isBlank() || "{}".equals(json.strip())) {
            return Map.of();
        }
        try {
            Map<String, Object> map = jsonUtils.fromJson(json, Map.class);
            return map == null ? Map.of() : map;
        } catch (RuntimeException e) {
            log.warn("问诊摘要健康数据快照 JSON 解析失败，按空展示：{}", e.getMessage());
            return Map.of();
        }
    }

    @Transactional
    public String createOrder(long user, OrderRequest form) {
        requireActiveUser(user);
        var previous = mapper.orderRequest(user, form.clientRequestId());
        if (previous != null) {
            if (!Objects.equals(previous.getReportId(), form.reportId())) {
                throw conflict();
            }
            return previous.getOrderNo();
        }
        var report = mapper.report(form.reportId());
        if (report == null) {
            throw missing();
        }
        var row = mapper.find(report.getConsultationId());
        if (row == null || row.getPatientId() != user) {
            throw missing();
        }
        var active = mapper.activeOrder(user, report.getId());
        if (active != null) {
            return active.getOrderNo();
        }
        requireDoctor(report.getDoctorUserId());
        String no = "CO" + UUID.randomUUID().toString().replace("-", "");
        mapper.insertOrder(no, user, report, form.clientRequestId());
        return no;
    }

    /** 同一事务完成扣款、医生入账、流水和阅读授权，重试先返回已完成订单。 */
    @Transactional
    public void pay(long user, String no) {
        var order = mapper.lockOrder(user, no);
        if (order == null) {
            throw missing();
        }
        if ("PAID".equals(order.getStatus())) {
            return;
        }
        if (!"PENDING".equals(order.getStatus())
                || order.getAmountCents() != 100
                || !"WALLET_SANDBOX".equals(order.getPaymentProvider())) {
            throw conflict();
        }
        long doctor = order.getDoctorUserId();
        if (user == doctor) {
            throw conflict();
        }
        // 先按相同顺序锁双方账号，再锁余额，避免两个付款事务反向等待。
        if (mapper.lockParticipants(Math.min(user, doctor), Math.max(user, doctor)).size() != 2) {
            throw new BizException(ErrorCode.BAD_REQUEST, "双方需开通钱包且账号有效");
        }
        requireDoctor(doctor);
        wallets.ensureAccount(Math.min(user, doctor));
        wallets.ensureAccount(Math.max(user, doctor));
        long first = wallets.lockBalance(Math.min(user, doctor));
        long second = wallets.lockBalance(Math.max(user, doctor));
        long patientBalance = user < doctor ? first : second;
        long doctorBalance = user < doctor ? second : first;
        if (patientBalance < 100) {
            throw new BizException(ErrorCode.BAD_REQUEST, "沙箱钱包余额不足，请先充值");
        }
        long creditedBalance = Math.addExact(doctorBalance, 100);
        if (mapper.debit(user) != 1
                || mapper.creditDoctor(doctor) != 1
                || mapper.markPaid(no) != 1) {
            throw conflict();
        }
        mapper.entry(no, user, -100, patientBalance - 100);
        mapper.entry(no, doctor, 100, creditedBalance);
    }

    private CaseView view(
            long viewer,
            ConsultationRow row,
            DoctorProfile profile,
            ConsultationReport report,
            boolean detail) {
        boolean mine = row.getPatientId() == viewer;
        boolean assigned = Objects.equals(row.getDoctorUserId(), viewer) && approved(profile);
        boolean visible = detail && (mine || assigned);
        String name = row.isAnonymous() ? "匿名糖友" : Objects.toString(row.getPatientName(), "糖友");
        return new CaseView(
                row.getId(),
                row.getTitle(),
                row.getTopic(),
                row.getStatus(),
                row.getTitle(),
                name,
                row.isAnonymous(),
                row.getCreatedAt(),
                visible ? row.getSymptoms() : null,
                visible ? row.getGlucoseNote() : null,
                visible ? row.getMedicationNote() : null,
                mine,
                visible,
                !mine && approved(profile) && "WAITING".equals(row.getStatus()),
                assigned && "IN_PROGRESS".equals(row.getStatus()),
                detail && (mine || assigned) ? reportView(viewer, row, profile, report) : null,
                row.getTopicName(),
                row.getVersion(),
                mine && "WAITING".equals(row.getStatus()) && row.getDoctorUserId() == null,
                mine && "WAITING".equals(row.getStatus()) && row.getDoctorUserId() == null);
    }

    private ReportView reportView(
            long viewer, ConsultationRow row, DoctorProfile profile, ConsultationReport report) {
        if (report == null) {
            return new ReportView(
                    null, row.getId(), false, "LOCKED", 100, null, null, null, null, null, null);
        }
        boolean unlocked =
                (Objects.equals(row.getDoctorUserId(), viewer) && approved(profile))
                        || (row.getPatientId() == viewer
                                && mapper.hasAccess(viewer, report.getId()));
        return new ReportView(
                report.getId(),
                row.getId(),
                true,
                unlocked ? "UNLOCKED" : "LOCKED",
                100,
                report.getDoctorName(),
                report.getSpecialty(),
                unlocked ? report.getAssessment() : null,
                unlocked ? report.getMedicationAdvice() : null,
                unlocked ? report.getFollowUpAdvice() : null,
                report.getCreatedAt());
    }

    private DoctorProfile requireDoctor(long user) {
        var profile = mapper.lockDoctor(user);
        if (!approved(profile) || mapper.doctor(user) == null) {
            throw new BizException(ErrorCode.FORBIDDEN, "请先完成医生身份审核");
        }
        return profile;
    }

    private void requireActiveUser(long user) {
        if (mapper.lockUser(user) == null) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
    }

    private boolean approved(DoctorProfile doctor) {
        return doctor != null && "APPROVED".equals(doctor.getStatus());
    }

    private boolean sameCase(ConsultationRow row, PublishRequest form) {
        return row.getTitle().equals(form.title())
                && row.getTopic().equals(form.topic())
                && row.getSymptoms().equals(form.symptoms())
                && row.getGlucoseNote().equals(form.glucoseNote())
                && row.getMedicationNote().equals(form.medicationNote())
                && row.isAnonymous() == form.anonymous();
    }

    private boolean sameReport(ConsultationReport row, ReportRequest form) {
        return row.getAssessment().equals(form.assessment())
                && row.getMedicationAdvice().equals(form.medicationAdvice())
                && row.getFollowUpAdvice().equals(form.followUpAdvice());
    }

    private String text(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请填写完整内容");
        }
        return value.strip();
    }

    private String optional(String value) {
        return value == null ? "" : value.strip();
    }

    private void checkPage(PageQuery page) {
        if (page.getPageNum() < 1 || page.getPageSize() < 1 || page.getPageSize() > 50) {
            throw new BizException(ErrorCode.BAD_REQUEST, "每页1～50条");
        }
    }

    private String filter(String value, Set<String> allowed) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (!allowed.contains(value)) {
            throw new BizException(ErrorCode.BAD_REQUEST);
        }
        return value;
    }

    /** 患者端兜底：打开详情或报告时，摘要缺失/失败就补投一次；PENDING 太久（消息可能丢了）也补投。补投是尽力而为，失败只记日志、绝不把「看报告」这个主流程搞挂。 */
    private void ensureSummaryQueued(long consultationId) {
        try {
            if (summaryPort.isReady(consultationId)) {
                return;
            }
            if (summaryPort.isPending(consultationId)) {
                var summary = summaryMapper.selectByConsultationId(consultationId);
                // 生成窗口（模型调用超时 60s + 裕量）内不打扰；超过说明消息大概率丢了，补投一次自愈。
                if (summary != null && summary.getUpdatedAt() != null
                        && summary.getUpdatedAt().isAfter(LocalDateTime.now().minusSeconds(90))) {
                    return;
                }
            }
            summaryPort.requestPending(consultationId);
            summaryJobs.publish(consultationId, "report");
        } catch (RuntimeException e) {
            log.warn("问诊摘要兜底补投失败 consultationId={} 原因={}", consultationId, e.getMessage());
        }
    }

    private BizException conflict() {
        return new BizException(ErrorCode.CONFLICT, "请求已处理或内容已变化，请刷新");
    }

    private BizException missing() {
        return new BizException(ErrorCode.NOT_FOUND, "问诊记录不存在或无权查看");
    }
}

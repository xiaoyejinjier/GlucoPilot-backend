package com.threadfit.glucopilot.user.admin.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.api.PageQuery;
import com.threadfit.glucopilot.common.api.PageResult;
import com.threadfit.glucopilot.common.audit.OpsAuditRecorder;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.glucose.entity.GlucoseNode;
import com.threadfit.glucopilot.glucose.entity.GlucoseRecord;
import com.threadfit.glucopilot.glucose.mapper.GlucoseRecordMapper;
import com.threadfit.glucopilot.glucose.period.service.GlucosePeriodService;
import com.threadfit.glucopilot.meal.service.MealRecordService;
import com.threadfit.glucopilot.meal.vo.MealVos;
import com.threadfit.glucopilot.profile.health.entity.UserHealth;
import com.threadfit.glucopilot.profile.health.mapper.UserHealthMapper;
import com.threadfit.glucopilot.user.dto.AdminUserDtos;
import com.threadfit.glucopilot.user.entity.UserAccount;
import com.threadfit.glucopilot.user.entity.UserAccountCancellation;
import com.threadfit.glucopilot.user.entity.UserCancelLogEntity;
import com.threadfit.glucopilot.user.entity.UserProfile;
import com.threadfit.glucopilot.user.cancellation.service.AccountCancellationRecovery;
import com.threadfit.glucopilot.user.mapper.UserAccountCancellationMapper;
import com.threadfit.glucopilot.user.mapper.UserAccountMapper;
import com.threadfit.glucopilot.user.mapper.UserCancelLogMapper;
import com.threadfit.glucopilot.user.mapper.UserProfileMapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

@ExtendWith(MockitoExtension.class)
class AdminUserServiceTest {

    @Mock private UserAccountMapper userAccountMapper;
    @Mock private UserProfileMapper userProfileMapper;
    @Mock private UserHealthMapper userHealthMapper;
    @Mock private GlucoseRecordMapper glucoseRecordMapper;
    @Mock private MealRecordService mealRecordService;
    @Mock private GlucosePeriodService glucosePeriodService;
    @Mock private UserAccountCancellationMapper cancellationMapper;
    @Mock private UserCancelLogMapper userCancelLogMapper;
    @Mock private AccountCancellationRecovery cancellationRecovery;
    @Mock private OpsAuditRecorder opsAuditRecorder;

    /** 冻结口径：趋势近 7 日 → 起止相差 6 天；饮食汇总近 30 日 → 相差 29 天。 */
    private static final long TREND_SPAN_DAYS = 6;

    private static final long MEAL_SPAN_DAYS = 29;

    @InjectMocks private AdminUserService service;

    @Test
    void userManagementDetailReturnsBoundPhoneWithoutAuthSecretsAndMissingUsersAreRejected() {
        var account = new UserAccount();
        account.setId(3L);
        account.setUsername("detail_user");
        account.setPhone("13812345678");
        account.setAccountStatus(1);
        when(userAccountMapper.selectById(3L)).thenReturn(account);
        when(glucoseRecordMapper.selectList(any())).thenReturn(List.of());
        when(mealRecordService.countActiveByUserIds(List.of(3L))).thenReturn(Map.of(3L, 2L));
        var detail = service.detail(3L);
        assertEquals("13812345678", detail.getPhone());
        assertEquals("138****5678", detail.getPhoneMasked());
        assertEquals(2, detail.getMealCount());
        assertThrows(BizException.class, () -> service.detail(4L));
    }

    @Test
    void pageUsesDatabaseRowsAndBuildsMetrics() {
        UserAccount account = new UserAccount();
        account.setId(3L);
        account.setUsername("test_user");
        account.setPhone("13812345678");
        account.setAccountStatus(1);
        account.setGmtCreate(LocalDateTime.of(2026, 9, 20, 10, 0));
        when(userAccountMapper.selectPage(any(), any()))
                .thenAnswer(
                        invocation -> {
                            Page<UserAccount> page = invocation.getArgument(0);
                            page.setRecords(List.of(account));
                            page.setTotal(1);
                            return page;
                        });

        UserProfile profile = new UserProfile();
        profile.setUserId(3L);
        profile.setNickname("测试用户");
        when(userProfileMapper.selectList(any())).thenReturn(List.of(profile));

        UserHealth health = new UserHealth();
        health.setUserId(3L);
        health.setAge(36);
        health.setDiabetesTypeText("2 型糖尿病");
        when(userHealthMapper.selectList(any())).thenReturn(List.of(health));

        GlucoseRecord target = glucose(3L, "6.1");
        GlucoseRecord high = glucose(3L, "9.2");
        when(glucoseRecordMapper.selectList(any())).thenReturn(List.of(target, high));

        when(mealRecordService.countActiveByUserIds(any())).thenReturn(Map.of(3L, 5L));

        PageResult<AdminUserDtos.UserItem> result = service.page(null, null, null, new PageQuery());

        assertEquals(1, result.getTotal());
        AdminUserDtos.UserItem item = result.getRecords().getFirst();
        assertEquals("3", item.getId());
        assertEquals("test_user", item.getUsername());
        assertEquals("测试用户", item.getNickname());
        assertEquals("138****5678", item.getPhoneMasked());
        assertEquals(2L, item.getRecordCount());
        assertEquals(5L, item.getMealCount());
        assertEquals(50, item.getComplianceRate());
    }

    @Test
    void updateStatusChangesActualAccount() {
        UserAccount account = new UserAccount();
        account.setId(3L);
        account.setAccountStatus(1);
        when(userAccountMapper.selectById(3L)).thenReturn(account);

        AdminUserDtos.UpdatedResult result = service.updateStatus(3L, 0);

        assertTrue(result.getUpdated());
        ArgumentCaptor<UserAccount> captor = ArgumentCaptor.forClass(UserAccount.class);
        verify(userAccountMapper).updateById(captor.capture());
        assertEquals(0, captor.getValue().getAccountStatus());
    }

    @Test
    void missingAccountUsesCommonNotFoundCode() {
        when(userAccountMapper.selectById(99L)).thenReturn(null);

        BizException error = assertThrows(BizException.class, () -> service.updateStatus(99L, 0));

        assertEquals(ErrorCode.NOT_FOUND, error.getErrorCode());
    }

    @Test
    void archiveMissingUserUsesCommonNotFoundCode() {
        when(userAccountMapper.selectById(99L)).thenReturn(null);

        BizException error = assertThrows(BizException.class, () -> service.archive(99L));

        assertEquals(ErrorCode.NOT_FOUND, error.getErrorCode());
    }

    @Test
    void archiveUsesFrozenWindowsAndPassesThroughRealData() {
        UserProfile profile = new UserProfile();
        profile.setUserId(3L);
        profile.setNickname("测试用户");
        UserHealth health = new UserHealth();
        health.setUserId(3L);
        health.setAge(36);
        health.setDiabetesTypeText("2 型糖尿病");
        health.setMedication("二甲双胍 0.5g bid");
        health.setExerciseHabit("每周快走 3 次");
        health.setDiagnosedYm("2021-06");
        health.setHeightCm(168);
        health.setWeightKg(new BigDecimal("66.5"));
        MealVos.ArchiveSummary meal =
                MealVos.ArchiveSummary.builder()
                        .recordDays(12)
                        .avgCarbsG(new BigDecimal("46"))
                        .avgCal(new BigDecimal("528"))
                        .topFoods(List.of("米饭", "鸡胸肉"))
                        .build();
        profile.setGender(1);
        stubArchiveDependencies(3L, profile, health, List.of(), List.of(), meal);

        AdminUserDtos.Archive archive = service.archive(3L);

        // 冻结口径断言「窗口长度」而非绝对日期，规避跨零点抖动
        ArgumentCaptor<QueryWrapper> glucoseCaptor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(glucoseRecordMapper).selectList(glucoseCaptor.capture());
        List<LocalDate> glucoseWindow = localDatesOf(glucoseCaptor.getValue());
        assertEquals(2, glucoseWindow.size());
        assertEquals(
                TREND_SPAN_DAYS,
                ChronoUnit.DAYS.between(glucoseWindow.get(0), glucoseWindow.get(1)));

        ArgumentCaptor<LocalDate> mealFrom = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> mealTo = ArgumentCaptor.forClass(LocalDate.class);
        verify(mealRecordService).archiveSummary(eq(3L), mealFrom.capture(), mealTo.capture());
        assertEquals(
                MEAL_SPAN_DAYS, ChronoUnit.DAYS.between(mealFrom.getValue(), mealTo.getValue()));

        assertEquals("3", archive.getUserId());
        assertEquals("测试用户", archive.getOwner().getNickname());
        assertEquals("138****5678", archive.getOwner().getPhoneMasked());
        assertEquals(36, archive.getOwner().getAge());
        assertEquals(1, archive.getOwner().getGender());
        assertEquals("男", archive.getOwner().getGenderText());
        assertEquals("2 型糖尿病", archive.getOwner().getDiabetesTypeText());
        assertEquals(LocalDateTime.of(2026, 9, 20, 10, 0), archive.getOwner().getRegisteredAt());
        assertEquals("二甲双胍 0.5g bid", archive.getProfile().getMedication());
        assertEquals("每周快走 3 次", archive.getProfile().getExerciseHabit());
        assertEquals("2021-06", archive.getProfile().getDiagnosedYm());
        // 身高/体重取自 user_health（profile.health 域）
        assertEquals(168, archive.getProfile().getHeight());
        assertEquals(0, new BigDecimal("66.5").compareTo(archive.getProfile().getWeight()));
        // 无数据源字段恒 null（AI 小结 TODO 未落库）
        assertNull(archive.getSummary());
        assertEquals(12, archive.getMealSummary().getRecordDays());
        assertEquals(0, new BigDecimal("46").compareTo(archive.getMealSummary().getAvgCarbsG()));
        assertEquals(0, new BigDecimal("528").compareTo(archive.getMealSummary().getAvgCal()));
        assertEquals(List.of("米饭", "鸡胸肉"), archive.getMealSummary().getTopFoods());
        assertTrue(archive.getTrend().isEmpty());
        assertTrue(archive.getNodeStats().isEmpty());
    }

    @Test
    void archiveBuildsTrendOnlyForRecordedDaysAndAppliesOkRateBoundary() {
        UserHealth health = new UserHealth();
        health.setUserId(3L);
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);
        List<GlucoseRecord> records =
                List.of(
                        glucoseAt(3L, yesterday, "before_breakfast", "5.5"),
                        glucoseAt(3L, today, "before_breakfast", "3.9"),
                        glucoseAt(3L, today, "after_breakfast", "7.8"));
        stubArchiveDependencies(
                3L,
                null,
                health,
                records,
                List.of(
                        node("before_breakfast", "早餐前"),
                        node("after_breakfast", "早餐后"),
                        node("before_lunch", "中餐前")),
                emptyMealSummary());

        AdminUserDtos.Archive archive = service.archive(3L);

        // 仅输出有记录的天
        assertEquals(2, archive.getTrend().size());
        assertEquals(yesterday, archive.getTrend().get(0).getDate());
        assertEquals(100, archive.getTrend().get(0).getOkRate());
        assertEquals(today, archive.getTrend().get(1).getDate());
        // 3.9 属达标区间（含下界），7.8 不达标（上界开）→ 1/2
        assertEquals(50, archive.getTrend().get(1).getOkRate());
        // 「中餐前」无记录 → 不出现在分时段
        assertEquals(2, archive.getNodeStats().size());
        assertEquals("before_breakfast", archive.getNodeStats().get(0).getNode());
        assertEquals("早餐前", archive.getNodeStats().get(0).getNodeName());
        assertEquals(2, archive.getNodeStats().get(0).getSamples());
        assertEquals("after_breakfast", archive.getNodeStats().get(1).getNode());
        assertEquals(1, archive.getNodeStats().get(1).getSamples());
    }

    @Test
    void archiveDerivesAgeFromBirthDateAndExposesProfileFields() {
        UserHealth health = new UserHealth();
        health.setUserId(3L);
        // 库中 age 与生日矛盾：有生日时生日优先，忽略 age
        health.setAge(99);
        health.setBirthDate(LocalDate.now().minusYears(30).minusDays(1));
        health.setBirthPrecision(1);
        health.setBloodType(2);
        health.setResidence("杭州");
        health.setOccupation("教师");
        stubArchiveDependencies(3L, null, health, List.of(), List.of(), emptyMealSummary());

        AdminUserDtos.Archive archive = service.archive(3L);

        assertEquals(30, archive.getOwner().getAge());
        assertEquals(health.getBirthDate().toString(), archive.getProfile().getBirthDate());
        assertEquals(1, archive.getProfile().getBirthPrecision());
        assertEquals(2, archive.getProfile().getBloodType());
        assertEquals("B", archive.getProfile().getBloodTypeText());
        assertEquals("杭州", archive.getProfile().getResidence());
        assertEquals("教师", archive.getProfile().getOccupation());
    }

    @Test
    void archiveFallsBackToStoredAgeWhenBirthDateMissing() {
        UserHealth health = new UserHealth();
        health.setUserId(3L);
        health.setAge(36);
        stubArchiveDependencies(3L, null, health, List.of(), List.of(), emptyMealSummary());

        AdminUserDtos.Archive archive = service.archive(3L);

        assertEquals(36, archive.getOwner().getAge());
        // 未填写的新字段保持 null，管理端展示为「未填写」
        assertNull(archive.getProfile().getBirthDate());
        assertNull(archive.getProfile().getBirthPrecision());
        assertNull(archive.getProfile().getBloodType());
        assertNull(archive.getProfile().getBloodTypeText());
        assertNull(archive.getProfile().getResidence());
        assertNull(archive.getProfile().getOccupation());
    }

    @Test
    void archiveFallsBackWhenProfileAndHealthMissing() {
        stubArchiveDependencies(7L, null, null, List.of(), List.of(), emptyMealSummary());

        AdminUserDtos.Archive archive = service.archive(7L);

        assertEquals("user_7", archive.getOwner().getNickname());
        assertEquals("未填写", archive.getOwner().getDiabetesTypeText());
        assertNull(archive.getOwner().getAge());
        assertNull(archive.getProfile().getBirthDate());
        assertNull(archive.getProfile().getBloodTypeText());
        assertNull(archive.getProfile().getResidence());
        assertNull(archive.getProfile().getOccupation());
        assertNull(archive.getProfile().getMedication());
        assertNull(archive.getProfile().getExerciseHabit());
        assertNull(archive.getProfile().getDiagnosedYm());
        // health 缺失时身高/体重回落 null
        assertNull(archive.getProfile().getHeight());
        assertNull(archive.getProfile().getWeight());
        // 空数据不抛异常，数值类回落 null
        assertNull(archive.getMealSummary().getAvgCarbsG());
        assertNull(archive.getMealSummary().getAvgCal());
        assertTrue(archive.getMealSummary().getTopFoods().isEmpty());
    }

    @Test
    void cancelStateOnlyAcceptsRecoverableOrExpired() {
        assertNull(AdminUserService.normalizeCancelState(null));
        assertNull(AdminUserService.normalizeCancelState("   "));
        assertEquals("recoverable", AdminUserService.normalizeCancelState(" RECOVERABLE "));
        assertEquals("expired", AdminUserService.normalizeCancelState("expired"));

        BizException error =
                assertThrows(
                        BizException.class,
                        () -> AdminUserService.normalizeCancelState("cancelled"));
        assertEquals(ErrorCode.BAD_REQUEST, error.getErrorCode());
    }

    @Test
    void pageExcludesCancelledTombstonesWhenNoStatusGiven() {
        stubEmptyPage();

        service.page(null, null, null, new PageQuery());

        QueryWrapper<UserAccount> wrapper = capturedPageWrapper();
        assertTrue(wrapper.getSqlSegment().contains("account_status <>"), wrapper.getSqlSegment());
        assertTrue(wrapper.getParamNameValuePairs().containsValue(3), "默认应排除已注销(3)");
    }

    @Test
    void pageSplitsRecoverableAndExpiredByIsolateUntil() {
        stubEmptyPage();
        service.page(null, null, "recoverable", new PageQuery());
        service.page(null, null, "expired", new PageQuery());

        ArgumentCaptor<QueryWrapper> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(userAccountMapper, times(2)).selectPage(any(), captor.capture());
        String recoverableSql = captor.getAllValues().get(0).getSqlSegment();
        String expiredSql = captor.getAllValues().get(1).getSqlSegment();

        // 两侧都固定 account_status = 4，再用活跃凭据的 isolate_until 分辨「还能救 / 已过期」
        assertTrue(recoverableSql.contains("account_status ="), recoverableSql);
        assertTrue(
                recoverableSql.contains(
                        "EXISTS (SELECT 1 FROM user_account_cancellation c"),
                recoverableSql);
        assertTrue(recoverableSql.contains("c.isolate_until >"), recoverableSql);
        assertTrue(expiredSql.contains("c.isolate_until <="), expiredSql);
        assertFalse(expiredSql.contains("account_status <>"), expiredSql);
    }

    @Test
    void detailFillsCancelExecutedAtForCancelledAccount() {
        UserAccount account = new UserAccount();
        account.setId(3L);
        account.setUsername("gone_user");
        account.setAccountStatus(3);
        when(userAccountMapper.selectById(3L)).thenReturn(account);
        when(userProfileMapper.selectOne(any())).thenReturn(null);
        when(userHealthMapper.selectOne(any())).thenReturn(null);
        when(glucoseRecordMapper.selectList(any())).thenReturn(List.of());
        when(mealRecordService.countActiveByUserIds(List.of(3L))).thenReturn(Map.of());
        UserAccountCancellation executed = new UserAccountCancellation();
        executed.setId(9L);
        executed.setStatus(2);
        executed.setExecutedAt(LocalDateTime.of(2026, 11, 20, 10, 12));
        when(cancellationMapper.selectList(any())).thenReturn(List.of(executed));

        AdminUserDtos.UserItem detail = service.detail(3L);

        assertEquals(LocalDateTime.of(2026, 11, 20, 10, 12), detail.getCancelExecutedAt());
        // 已注销账号的注销原因要走 /cancellation 的 history，而不是列表/详情字段
        assertNull(detail.getCancelReasonCode());
        assertNull(detail.getCancelVerifyChannel());
    }

    @Test
    void detailSkipsExecutionLookupForActiveAccount() {
        UserAccount account = new UserAccount();
        account.setId(3L);
        account.setUsername("active_user");
        account.setAccountStatus(1);
        when(userAccountMapper.selectById(3L)).thenReturn(account);
        when(userProfileMapper.selectOne(any())).thenReturn(null);
        when(userHealthMapper.selectOne(any())).thenReturn(null);
        when(glucoseRecordMapper.selectList(any())).thenReturn(List.of());
        when(mealRecordService.countActiveByUserIds(List.of(3L))).thenReturn(Map.of());

        AdminUserDtos.UserItem detail = service.detail(3L);

        assertNull(detail.getCancelExecutedAt());
        verify(cancellationMapper, never()).selectList(any());
    }

    @Test
    void cancellationTraceReturnsCurrentHistoryAndLogs() {
        UserAccount account = new UserAccount();
        account.setId(3L);
        account.setAccountStatus(4);
        when(userAccountMapper.selectById(3L)).thenReturn(account);

        LocalDateTime deadline = LocalDateTime.now().plusDays(5).withNano(0);
        UserAccountCancellation active = new UserAccountCancellation();
        active.setId(12L);
        active.setStatus(0);
        active.setMode(2);
        active.setReasonCode(2);
        active.setVerifyChannel(1);
        active.setPreStatus(1);
        active.setRequestedAt(deadline.minusDays(7));
        active.setIsolateUntil(deadline);
        when(cancellationRecovery.findActive(3L)).thenReturn(active);

        UserAccountCancellation recovered = new UserAccountCancellation();
        recovered.setId(8L);
        recovered.setStatus(3);
        recovered.setRequestedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        recovered.setRecoveredAt(LocalDateTime.of(2026, 1, 2, 0, 0));
        when(cancellationMapper.selectList(any())).thenReturn(List.of(active, recovered));
        when(userCancelLogMapper.selectList(any()))
                .thenReturn(
                        List.of(
                                UserCancelLogEntity.builder()
                                        .actionType(UserCancelLogEntity.ACTION_ADMIN_RECOVER)
                                        .fromStatus(4)
                                        .toStatus(1)
                                        .operatorType(UserCancelLogEntity.OPERATOR_ADMIN)
                                        .operatorId(1001L)
                                        .remark("用户来电核实本人，已恢复")
                                        .createdAt(LocalDateTime.of(2026, 1, 2, 0, 0))
                                        .build()));

        AdminUserDtos.CancellationTrace trace = service.cancellationTrace(3L);

        assertEquals(12L, trace.getCurrent().getCancellationId());
        assertEquals(2, trace.getCurrent().getReasonCode());
        assertEquals(1, trace.getCurrent().getVerifyChannel());
        assertTrue(trace.getCurrent().getRecoverable());
        assertEquals(
                epochMillis(deadline.plusMinutes(5)), trace.getCurrent().getPurgeEligibleAt());
        assertEquals(2, trace.getHistory().size());
        assertEquals(epochMillis(LocalDateTime.of(2026, 1, 2, 0, 0)), trace.getHistory().get(1).getRecoveredAt());
        assertEquals(1, trace.getLogs().size());
        assertEquals("ADMIN", trace.getLogs().getFirst().getOperatorType());
        assertEquals("用户来电核实本人，已恢复", trace.getLogs().getFirst().getRemark());
    }

    @Test
    void cancellationTraceHasNoCurrentAfterPurge() {
        UserAccount account = new UserAccount();
        account.setId(3L);
        account.setAccountStatus(3);
        when(userAccountMapper.selectById(3L)).thenReturn(account);
        UserAccountCancellation executed = new UserAccountCancellation();
        executed.setId(9L);
        executed.setStatus(2);
        executed.setReasonCode(3);
        executed.setExecutedAt(LocalDateTime.of(2026, 11, 20, 10, 12));
        when(cancellationMapper.selectList(any())).thenReturn(List.of(executed));

        AdminUserDtos.CancellationTrace trace = service.cancellationTrace(3L);

        assertNull(trace.getCurrent());
        assertEquals(1, trace.getHistory().size());
        assertEquals(3, trace.getHistory().getFirst().getReasonCode());
        assertTrue(trace.getLogs().isEmpty());
    }

    @Test
    void adminRecoverRejectsRemarkOutsideEightToTwoHundred() {
        BizException blank =
                assertThrows(
                        BizException.class, () -> service.recoverCancellation(3L, "        "));
        assertEquals(ErrorCode.BAD_REQUEST, blank.getErrorCode());

        BizException tooShort =
                assertThrows(BizException.class, () -> service.recoverCancellation(3L, "太短"));
        assertEquals(ErrorCode.BAD_REQUEST, tooShort.getErrorCode());

        BizException tooLong =
                assertThrows(
                        BizException.class,
                        () -> service.recoverCancellation(3L, "恢".repeat(201)));
        assertEquals(ErrorCode.BAD_REQUEST, tooLong.getErrorCode());
    }

    @Test
    void adminRecoverWritesTrimmedRemarkIntoAuditLog() {
        UserAccount account = new UserAccount();
        account.setId(3L);
        account.setAccountStatus(4);
        when(userAccountMapper.selectById(3L)).thenReturn(account);
        UserAccountCancellation active = new UserAccountCancellation();
        active.setId(12L);
        active.setStatus(0);
        active.setIsolateUntil(LocalDateTime.now().plusDays(3));
        active.setPreStatus(1);
        when(cancellationRecovery.findActive(3L)).thenReturn(active);
        when(userAccountMapper.casRecoverFromCancellation(3L, 1)).thenReturn(1);
        when(cancellationMapper.markRecovered(eq(12L), any())).thenReturn(1);

        AdminUserDtos.RecoverResult result =
                service.recoverCancellation(3L, "  用户来电核实本人，已恢复  ");

        assertEquals(1, result.getAccountStatus());
        ArgumentCaptor<UserCancelLogEntity> logCaptor =
                ArgumentCaptor.forClass(UserCancelLogEntity.class);
        verify(userCancelLogMapper).insertIgnore(logCaptor.capture());
        assertEquals("用户来电核实本人，已恢复", logCaptor.getValue().getRemark());
        assertEquals(
                UserCancelLogEntity.ACTION_ADMIN_RECOVER, logCaptor.getValue().getActionType());
    }

    /** 空结果分页桩：只为拿到 service 构造的 wrapper，验证 SQL 片段。 */
    private void stubEmptyPage() {
        when(userAccountMapper.selectPage(any(), any()))
                .thenAnswer(
                        invocation -> {
                            Page<UserAccount> page = invocation.getArgument(0);
                            page.setRecords(List.of());
                            page.setTotal(0);
                            return page;
                        });
    }

    @SuppressWarnings("unchecked")
    private QueryWrapper<UserAccount> capturedPageWrapper() {
        ArgumentCaptor<QueryWrapper<UserAccount>> captor =
                ArgumentCaptor.forClass(QueryWrapper.class);
        verify(userAccountMapper).selectPage(any(), captor.capture());
        return captor.getValue();
    }

    private static long epochMillis(LocalDateTime time) {
        return time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** 统一桩：档案聚合所依赖的 6 个读取入口，按用例给足返回值（避免 STRICT_STUBS 多余桩）。 */
    private void stubArchiveDependencies(
            Long userId,
            UserProfile profile,
            UserHealth health,
            List<GlucoseRecord> records,
            List<GlucoseNode> nodes,
            MealVos.ArchiveSummary mealSummary) {
        UserAccount account = new UserAccount();
        account.setId(userId);
        account.setUsername("user_" + userId);
        account.setPhone("13812345678");
        account.setAccountStatus(1);
        account.setGmtCreate(LocalDateTime.of(2026, 9, 20, 10, 0));
        when(userAccountMapper.selectById(userId)).thenReturn(account);
        when(userProfileMapper.selectOne(any())).thenReturn(profile);
        when(userHealthMapper.selectOne(any())).thenReturn(health);
        when(glucoseRecordMapper.selectList(any())).thenReturn(records);
        when(glucosePeriodService.listEnabledNodes()).thenReturn(nodes);
        when(mealRecordService.archiveSummary(anyLong(), any(), any())).thenReturn(mealSummary);
    }

    /** 从 QueryWrapper 参数表中取出 LocalDate 实参，用于断言冻结窗口。 */
    private static List<LocalDate> localDatesOf(QueryWrapper<?> wrapper) {
        // MP 3.5.x 的条件参数是懒登记：先触发一次 SQL 段生成，paramNameValuePairs 才会有值
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs().values().stream()
                .filter(LocalDate.class::isInstance)
                .map(LocalDate.class::cast)
                .sorted()
                .toList();
    }

    private static GlucoseRecord glucoseAt(
            Long userId, LocalDate date, String nodeCode, String value) {
        GlucoseRecord row = new GlucoseRecord();
        row.setUserId(userId);
        row.setRecordDate(date);
        row.setNodeCode(nodeCode);
        row.setGlucoseValue(new BigDecimal(value));
        return row;
    }

    private static GlucoseNode node(String nodeCode, String nodeName) {
        GlucoseNode node = new GlucoseNode();
        node.setNodeCode(nodeCode);
        node.setNodeName(nodeName);
        node.setIsEnabled(1);
        return node;
    }

    private static MealVos.ArchiveSummary emptyMealSummary() {
        return MealVos.ArchiveSummary.builder().recordDays(0).topFoods(List.of()).build();
    }

    private static GlucoseRecord glucose(Long userId, String value) {
        GlucoseRecord row = new GlucoseRecord();
        row.setUserId(userId);
        row.setGlucoseValue(new BigDecimal(value));
        return row;
    }
}

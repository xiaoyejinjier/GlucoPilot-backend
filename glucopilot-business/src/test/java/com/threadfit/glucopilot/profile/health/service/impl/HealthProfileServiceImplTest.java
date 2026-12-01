package com.threadfit.glucopilot.profile.health.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.profile.health.dto.HealthDtos.HealthPatchRequest;
import com.threadfit.glucopilot.profile.health.dto.HealthDtos.HealthSaveRequest;
import com.threadfit.glucopilot.profile.health.dto.HealthDtos.HealthView;
import com.threadfit.glucopilot.profile.health.entity.UserHealth;
import com.threadfit.glucopilot.profile.health.mapper.UserHealthMapper;
import com.threadfit.glucopilot.profile.health.support.AgeCalculator;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HealthProfileServiceImplTest {

    private static final Long USER_ID = 1L;

    @Mock
    private UserHealthMapper userHealthMapper;

    @Mock
    private com.threadfit.glucopilot.profile.health.mapper.HealthRecordMapper healthRecordMapper;

    @InjectMocks
    private HealthProfileServiceImpl service;

    @Test
    void accountPurgeAlsoRemovesPrivateHospitalRecords() {
        service.purgeAccountData(USER_ID);
        verify(healthRecordMapper).purge(USER_ID);
        verify(userHealthMapper).purgeByUserId(USER_ID);
    }

    @BeforeAll
    static void initTableInfo() {
        // 纯单测无 MyBatis 容器，LambdaUpdateWrapper 解析实体列需要手动注册 TableInfo
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), UserHealth.class);
    }

    @Test
    void saveHealthDerivesTypeTextAndKeepsProvidedFields() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthSaveRequest request = new HealthSaveRequest();
        request.setDiabetesType(2);
        request.setAge(58);
        request.setDiagnosedYm("2020-03");
        request.setHeight(168);
        request.setWeight(new BigDecimal("66.5"));

        HealthView view = service.saveHealth(USER_ID, request);

        // 全量保存：非 null 字段走 entity
        ArgumentCaptor<UserHealth> entityCaptor = ArgumentCaptor.forClass(UserHealth.class);
        verify(userHealthMapper).update(entityCaptor.capture(), any());
        UserHealth entity = entityCaptor.getValue();
        assertEquals(1L, entity.getId());
        assertEquals(2, entity.getDiabetesType());
        assertEquals("2 型糖尿病", entity.getDiabetesTypeText());
        assertEquals(58, entity.getAge());
        assertEquals("2020-03", entity.getDiagnosedYm());
        assertEquals(168, entity.getHeightCm());
        assertEquals(0, new BigDecimal("66.5").compareTo(entity.getWeightKg()));
        // 未填字段显式清空（entity 保持 null，由 wrapper SET NULL）
        assertNull(entity.getMedication());
        assertEquals("2 型糖尿病", view.getDiabetesTypeText());
        assertEquals(168, view.getHeight());
        assertEquals(0, new BigDecimal("66.5").compareTo(view.getWeight()));
    }

    @Test
    void saveHealthClearsBodyMetricsWhenAbsent() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        // 仅提交糖尿病类型 → 身高/体重按"清空"处理
        HealthSaveRequest request = new HealthSaveRequest();
        request.setDiabetesType(2);

        HealthView view = service.saveHealth(USER_ID, request);

        ArgumentCaptor<UserHealth> entityCaptor = ArgumentCaptor.forClass(UserHealth.class);
        verify(userHealthMapper).update(entityCaptor.capture(), any());
        // 置空字段不写入 entity（改由 wrapper SET NULL），视图回落 null
        assertNull(entityCaptor.getValue().getHeightCm());
        assertNull(entityCaptor.getValue().getWeightKg());
        assertNull(view.getHeight());
        assertNull(view.getWeight());
    }

    @Test
    void saveHealthDefaultsTypeToUnspecifiedAndRejectsFutureYm() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthSaveRequest request = new HealthSaveRequest();
        request.setDiagnosedYm(YearMonth.now().plusMonths(1).toString());

        assertThrows(BizException.class, () -> service.saveHealth(USER_ID, request));
        verify(userHealthMapper, never()).update(any(), any());
    }

    @Test
    void saveHealthUnspecifiedTypeDerivesUnfilledText() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthSaveRequest request = new HealthSaveRequest();

        HealthView view = service.saveHealth(USER_ID, request);

        assertEquals(0, view.getDiabetesType());
        assertEquals("未填写", view.getDiabetesTypeText());
    }

    @Test
    void healthViewOfReadsExistingRow() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthView view = service.healthViewOf(USER_ID);

        assertEquals(2, view.getDiabetesType());
        assertEquals("2 型糖尿病", view.getDiabetesTypeText());
        verify(userHealthMapper, never()).insert(any(UserHealth.class));
    }

    @Test
    void healthViewOfCreatesRowWhenMissing() {
        when(userHealthMapper.selectOne(any())).thenReturn(null);

        service.healthViewOf(USER_ID);

        // 缺失兜底新建，避免历史数据 500
        ArgumentCaptor<UserHealth> insertCaptor = ArgumentCaptor.forClass(UserHealth.class);
        verify(userHealthMapper).insert(insertCaptor.capture());
        assertEquals(USER_ID, insertCaptor.getValue().getUserId());
        assertEquals(0, insertCaptor.getValue().getDiabetesType());
    }

    @Test
    void saveHealthDerivesAgeAndPrecisionFromBirthDate() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthSaveRequest request = new HealthSaveRequest();
        request.setBirthDate("1990-06-15");

        HealthView view = service.saveHealth(USER_ID, request);

        ArgumentCaptor<UserHealth> entityCaptor = ArgumentCaptor.forClass(UserHealth.class);
        verify(userHealthMapper).update(entityCaptor.capture(), any());
        UserHealth entity = entityCaptor.getValue();
        assertEquals(LocalDate.of(1990, 6, 15), entity.getBirthDate());
        assertEquals(1, entity.getBirthPrecision());
        assertEquals(AgeCalculator.computeAge(LocalDate.of(1990, 6, 15)), entity.getAge());
        assertEquals("1990-06-15", view.getBirthDate());
        assertEquals(AgeCalculator.computeAge(LocalDate.of(1990, 6, 15)), view.getAge());
    }

    @Test
    void saveHealthIgnoresAgeWhenBirthDateProvided() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthSaveRequest request = new HealthSaveRequest();
        request.setBirthDate("1990-06-15");
        request.setAge(99);

        HealthView view = service.saveHealth(USER_ID, request);

        assertEquals(AgeCalculator.computeAge(LocalDate.of(1990, 6, 15)), view.getAge());
    }

    @Test
    void saveHealthKeepsDerivedAgeWhenExistingHasBirthDate() {
        UserHealth existing = health();
        existing.setBirthDate(LocalDate.of(1985, 3, 20));
        existing.setBirthPrecision(1);
        when(userHealthMapper.selectOne(any())).thenReturn(existing);

        HealthSaveRequest request = new HealthSaveRequest();
        request.setAge(99);

        HealthView view = service.saveHealth(USER_ID, request);

        // 旧客户端不带生日、库中已有生日：忽略 age，不触碰 age 列
        ArgumentCaptor<UserHealth> entityCaptor = ArgumentCaptor.forClass(UserHealth.class);
        verify(userHealthMapper).update(entityCaptor.capture(), any());
        assertNull(entityCaptor.getValue().getAge());
        assertEquals(AgeCalculator.computeAge(LocalDate.of(1985, 3, 20)), view.getAge());
    }

    @Test
    void saveHealthRejectsFutureBirthDate() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthSaveRequest request = new HealthSaveRequest();
        request.setBirthDate(LocalDate.now().plusDays(1).toString());

        assertThrows(BizException.class, () -> service.saveHealth(USER_ID, request));
        verify(userHealthMapper, never()).update(any(), any());
    }

    @Test
    void saveHealthRejectsInvalidBirthDate() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthSaveRequest request = new HealthSaveRequest();
        request.setBirthDate("1990-02-30");

        assertThrows(BizException.class, () -> service.saveHealth(USER_ID, request));
        verify(userHealthMapper, never()).update(any(), any());
    }

    @Test
    void saveHealthClearsBirthDateOnEmptyString() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthSaveRequest request = new HealthSaveRequest();
        request.setBirthDate("");

        HealthView view = service.saveHealth(USER_ID, request);

        ArgumentCaptor<UserHealth> entityCaptor = ArgumentCaptor.forClass(UserHealth.class);
        verify(userHealthMapper).update(entityCaptor.capture(), any());
        assertNull(entityCaptor.getValue().getBirthDate());
        assertNull(view.getBirthDate());
        assertNull(view.getAge());
    }

    @Test
    void saveHealthDerivesBloodTypeText() {
        when(userHealthMapper.selectOne(any())).thenReturn(health());

        HealthSaveRequest request = new HealthSaveRequest();
        request.setBloodType(2);

        HealthView view = service.saveHealth(USER_ID, request);

        assertEquals(2, view.getBloodType());
        assertEquals("B", view.getBloodTypeText());
    }

    @Test
    void patchBirthdayUpdatesOnlyBirthDate() {
        when(userHealthMapper.selectOne(any())).thenReturn(health(), updatedWithBirth());

        HealthPatchRequest request = new HealthPatchRequest();
        request.setBirthDate("1990-06-15");

        HealthView view = service.patchBirthday(USER_ID, request);

        assertEquals("1990-06-15", view.getBirthDate());
        assertEquals(1, view.getBirthPrecision());
        assertEquals(AgeCalculator.computeAge(LocalDate.of(1990, 6, 15)), view.getAge());
        // 局部更新不触碰其他字段（medication 保留）
        assertEquals("二甲双胍", view.getMedication());
    }

    @Test
    void patchBirthdayRejectsEmptyRequest() {
        HealthPatchRequest request = new HealthPatchRequest();

        assertThrows(BizException.class, () -> service.patchBirthday(USER_ID, request));
        verify(userHealthMapper, never()).update(any(), any());
    }

    @Test
    void patchBirthdayClearsOnEmptyString() {
        when(userHealthMapper.selectOne(any())).thenReturn(health(), health());

        HealthPatchRequest request = new HealthPatchRequest();
        request.setBirthDate("");

        HealthView view = service.patchBirthday(USER_ID, request);

        assertNull(view.getBirthDate());
        assertNull(view.getAge());
    }

    private static UserHealth updatedWithBirth() {
        UserHealth updated = health();
        updated.setBirthDate(LocalDate.of(1990, 6, 15));
        updated.setBirthPrecision(1);
        updated.setAge(AgeCalculator.computeAge(LocalDate.of(1990, 6, 15)));
        return updated;
    }

    private static UserHealth health() {
        UserHealth health = new UserHealth();
        health.setId(1L);
        health.setUserId(USER_ID);
        health.setDiabetesType(2);
        health.setDiabetesTypeText("2 型糖尿病");
        health.setMedication("二甲双胍");
        return health;
    }
}

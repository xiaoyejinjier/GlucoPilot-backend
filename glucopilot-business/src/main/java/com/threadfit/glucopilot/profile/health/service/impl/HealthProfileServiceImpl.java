package com.threadfit.glucopilot.profile.health.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.profile.health.dto.HealthDtos.HealthPatchRequest;
import com.threadfit.glucopilot.profile.health.dto.HealthDtos.HealthSaveRequest;
import com.threadfit.glucopilot.profile.health.dto.HealthDtos.HealthView;
import com.threadfit.glucopilot.profile.health.entity.UserHealth;
import com.threadfit.glucopilot.profile.health.mapper.UserHealthMapper;
import com.threadfit.glucopilot.profile.health.service.HealthProfileService;
import com.threadfit.glucopilot.profile.health.support.AgeCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;

@Service
@RequiredArgsConstructor
public class HealthProfileServiceImpl implements HealthProfileService {

    /**
     * 健康档案（user_health）服务实现。
     * 单行表、一用户一份活跃档案（uk_user_active(user_id, is_deleted) 保证）。
     * 保存语义为"全量提交"：入参 null 表示"清空该项恢复未填写"，而非忽略；
     * 因此采用 entity（承载有值字段，触发审计填充）+ wrapper.set(field, null)
     * （承载置空字段）的双写方案，合一次 update 防旧值残留。
     * 例外：glucoseGoalProfile（血糖控制目标人群）null = "不修改"，保留库中原值——
     * 旧版本客户端全量提交不带该字段时不得静默重置（方案 R7）。
     * diabetesTypeText 服务端派生、avatar/脱敏等由 user 侧聚合负责，本模块不依赖 user 实现。
     */

    /** 糖尿病类型文案，下标即 CodeEnum.DiabetesType 的枚举码；与前端 utils/mappers.js 对齐。 */
    private static final String[] DIABETES_TYPE_TEXT = {
            "未填写", "1 型糖尿病", "2 型糖尿病", "妊娠糖尿病", "其他"
    };

    /** 血型文案，下标即血型编码（0未知/1A/2B/3AB/4O）。 */
    private static final String[] BLOOD_TYPE_TEXT = {
            "未知", "A", "B", "AB", "O"
    };

    private final UserHealthMapper userHealthMapper;
    private final com.threadfit.glucopilot.profile.health.mapper.HealthRecordMapper healthRecordMapper;

    @Override
    public HealthView healthViewOf(Long userId) {
        return toHealthView(requireHealth(userId));
    }

    /**
     * 全量保存健康档案（幂等覆盖，非补丁式增量）。
     * 校验规则：
     * - diagnosedYm 需匹配 YYYY-MM（由 DTO @Pattern 前置校验），且不得晚于当前月，否则抛 40001(BizException)；
     * - diabetesType 入参范围 [0,4]（@Min/@Max），展示文案 diabetesTypeText 由服务端按
     *   diabetesType(0未填/1一型/2二型/3妊娠/4其他) 派生，忽略客户端直接传入的文本，保证二者自洽；
     * - targetFasting / targetPostprandial 限 1.0~33.3 mmol/L（DTO @DecimalMin/@DecimalMax）；
     * - glucoseGoalProfile 限 0~3（DTO @Min/@Max）。
     * null 语义：字段为 null/空白表示"清空该项恢复未填写"，glucoseGoalProfile 除外（null = 不修改）。
     * @param userId 当前登录用户 id（必填）
     * @param request 全量提交的档案字段
     * @return 保存后的健康档案视图
     */
    @Override
    @Transactional
    public HealthView saveHealth(Long userId, HealthSaveRequest request) {
        UserHealth existing = requireHealth(userId);

        // 确诊年月晚于当前月即拒绝（防误填未来日期），空值不校验
        if (request.getDiagnosedYm() != null
                && YearMonth.parse(request.getDiagnosedYm()).isAfter(YearMonth.now())) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "确诊年月不能晚于当前月");
        }

        // 全量保存：有值字段非 null 走 entity（触发 AuditMetaObjectHandler 填充 gmt_modified/updated_by），
        // 置空字段 null/空白 走 wrapper.set(该列, NULL)；二者合并成同一条 update，
        // 避免只写 entity 时 MyBatis-Plus 默认跳过 null 列导致旧值残留。
        UserHealth entity = new UserHealth();
        entity.setId(existing.getId());
        // 旧客户端不带出生日期时，继承库中生日用于返回视图的年龄派生（update 重复写原值无害）
        if (request.getBirthDate() == null) {
            entity.setBirthDate(existing.getBirthDate());
            entity.setBirthPrecision(existing.getBirthPrecision());
        }
        LambdaUpdateWrapper<UserHealth> wrapper = new LambdaUpdateWrapper<UserHealth>()
                .eq(UserHealth::getId, existing.getId());

        // 未传糖尿病类型按"未填写(0)"处理
        int diabetesType = request.getDiabetesType() == null ? 0 : request.getDiabetesType();
        entity.setDiabetesType(diabetesType);
        // 展示文案由服务端按编号派生写入，不采用请求里的自由文本，保证与 diabetes_type 一致
        entity.setDiabetesTypeText(diabetesTypeTextOf(diabetesType));

        // 空白字符串归一化为 null，命中 null 即视为"清空"走 wrapper 置空
        String diagnosedYm = nullIfBlank(request.getDiagnosedYm());
        if (diagnosedYm != null) {
            entity.setDiagnosedYm(diagnosedYm);
        } else {
            wrapper.set(UserHealth::getDiagnosedYm, null);
        }
        // 出生日期为唯一数据源；age 仅作旧客户端兼容（三态，见方案 5.3）
        if (request.getBirthDate() != null) {
            applyBirthDate(entity, wrapper, request.getBirthDate());
        } else if (existing.getBirthDate() == null) {
            // 旧客户端不带生日、库中无生日：兼容写入 age（全量语义 null=清空）
            if (request.getAge() != null) {
                entity.setAge(request.getAge());
            } else {
                wrapper.set(UserHealth::getAge, null);
            }
        }
        // 旧客户端不带生日、库中已有生日：忽略 age，保留派生值（不触碰 age 列）
        String medication = nullIfBlank(request.getMedication());
        if (medication != null) {
            entity.setMedication(medication);
        } else {
            wrapper.set(UserHealth::getMedication, null);
        }
        String exerciseHabit = nullIfBlank(request.getExerciseHabit());
        if (exerciseHabit != null) {
            entity.setExerciseHabit(exerciseHabit);
        } else {
            wrapper.set(UserHealth::getExerciseHabit, null);
        }
        if (request.getHeight() != null) {
            entity.setHeightCm(request.getHeight());
        } else {
            wrapper.set(UserHealth::getHeightCm, null);
        }
        if (request.getWeight() != null) {
            entity.setWeightKg(request.getWeight());
        } else {
            wrapper.set(UserHealth::getWeightKg, null);
        }
        if (request.getTargetFasting() != null) {
            entity.setTargetFasting(request.getTargetFasting());
        } else {
            wrapper.set(UserHealth::getTargetFasting, null);
        }
        if (request.getTargetPostprandial() != null) {
            entity.setTargetPostprandial(request.getTargetPostprandial());
        } else {
            wrapper.set(UserHealth::getTargetPostprandial, null);
        }
        // glucoseGoalProfile 为例外语义（null = 不修改）：仅在有值时写入，不清空、不 wrapper.set(null)。
        // MyBatis-Plus update 对 entity 的 null 字段默认跳过 SET，故 null 时该列自然保留原值（方案 R7）。
        if (request.getGlucoseGoalProfile() != null) {
            entity.setGlucoseGoalProfile(request.getGlucoseGoalProfile());
        }
        // 新字段（null=不修改，显式空值/0=清空）
        if (request.getBloodType() != null) {
            entity.setBloodType(request.getBloodType());
        }
        if (request.getResidence() != null) {
            String residence = request.getResidence().trim();
            if (residence.isEmpty()) {
                wrapper.set(UserHealth::getResidence, null);
            } else {
                entity.setResidence(residence);
            }
        }
        if (request.getOccupation() != null) {
            String occupation = request.getOccupation().trim();
            if (occupation.isEmpty()) {
                wrapper.set(UserHealth::getOccupation, null);
            } else {
                entity.setOccupation(occupation);
            }
        }

        userHealthMapper.update(entity, wrapper);
        entity.setUserId(existing.getUserId());
        return toHealthView(entity);
    }

    /** 局部更新出生年月（个人信息页专用），避免全量 PUT 清空其他字段。 */
    @Override
    @Transactional
    public HealthView patchBirthday(Long userId, HealthPatchRequest request) {
        if (request.getBirthDate() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "至少提交一个待修改字段");
        }
        UserHealth existing = requireHealth(userId);

        UserHealth entity = new UserHealth();
        entity.setId(existing.getId());
        LambdaUpdateWrapper<UserHealth> wrapper = new LambdaUpdateWrapper<UserHealth>()
                .eq(UserHealth::getId, existing.getId());

        applyBirthDate(entity, wrapper, request.getBirthDate());

        userHealthMapper.update(entity, wrapper);
        return toHealthView(requireHealth(userId));
    }

    /** 账号注销：物理删除健康档案（幂等，重复调用返回 0 行受影响）。 */
    @Override
    @Transactional
    public void purgeAccountData(Long userId) {
        healthRecordMapper.purge(userId);
        userHealthMapper.purgeByUserId(userId);
    }

    /** 读取当前用户健康档案行；行缺失时兜底插入一条"未填写(0)"的新行并返回，
     *  避免历史数据导致空指针 500；与 user 侧 requireProfile/requireAccount 行为一致。 */
    private UserHealth requireHealth(Long userId) {
        UserHealth health = userHealthMapper.selectOne(new LambdaQueryWrapper<UserHealth>()
                .eq(UserHealth::getUserId, userId)
                .last("LIMIT 1"));
        if (health != null) {
            return health;
        }
        // 兜底新建：先把该用户的健康档案行落库，后续 update 才有可依据的主键 id
        UserHealth created = new UserHealth();
        created.setUserId(userId);
        created.setDiabetesType(0);
        created.setGlucoseGoalProfile(0);
        userHealthMapper.insert(created);
        return created;
    }

    /** 按糖尿病类型编号取展示文案；越界（0~4 之外）防御性返回 null。 */
    private static String diabetesTypeTextOf(int code) {
        return code >= 0 && code < DIABETES_TYPE_TEXT.length ? DIABETES_TYPE_TEXT[code] : null;
    }

    /** 空白串归一化为 null：null 与纯空白均视为"未填写"，与保存的置空语义一致。 */
    private static String nullIfBlank(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 实体 → 前端视图；id 转字符串对外暴露（避免精度/类型暴露内部自增 id）。 */
    private static HealthView toHealthView(UserHealth h) {
        return HealthView.builder()
                .id(String.valueOf(h.getId()))
                .diabetesType(h.getDiabetesType())
                .diabetesTypeText(h.getDiabetesTypeText())
                .diagnosedYm(h.getDiagnosedYm())
                .age(resolveAge(h))
                .medication(h.getMedication())
                .exerciseHabit(h.getExerciseHabit())
                .height(h.getHeightCm())
                .weight(h.getWeightKg())
                .targetFasting(h.getTargetFasting())
                .targetPostprandial(h.getTargetPostprandial())
                .glucoseGoalProfile(h.getGlucoseGoalProfile())
                .birthDate(h.getBirthDate() == null ? null : h.getBirthDate().toString())
                .birthPrecision(h.getBirthPrecision())
                .bloodType(h.getBloodType())
                .bloodTypeText(bloodTypeTextOf(h.getBloodType()))
                .residence(h.getResidence())
                .occupation(h.getOccupation())
                .build();
    }

    /** 应用出生日期（非 null）："" 清空生日与派生年龄，有值解析+校验+写生日与派生年龄。 */
    private static void applyBirthDate(UserHealth entity, LambdaUpdateWrapper<UserHealth> wrapper,
                                       String birthDate) {
        String v = birthDate.trim();
        if (v.isEmpty()) {
            entity.setBirthDate(null);
            entity.setBirthPrecision(null);
            wrapper.set(UserHealth::getBirthDate, null);
            wrapper.set(UserHealth::getBirthPrecision, null);
            wrapper.set(UserHealth::getAge, null);
            return;
        }
        LocalDate parsed = AgeCalculator.parse(v);
        AgeCalculator.validateRange(parsed);
        entity.setBirthDate(parsed);
        entity.setBirthPrecision(AgeCalculator.precisionOf(v));
        entity.setAge(AgeCalculator.computeAge(parsed));
    }

    /** 年龄视图：以出生日期实时计算为权威；无生日时回退 age 列（旧数据兼容）。 */
    private static Integer resolveAge(UserHealth h) {
        if (h.getBirthDate() != null) {
            return AgeCalculator.computeAge(h.getBirthDate());
        }
        return h.getAge();
    }

    /** 按血型编码取展示文案；越界防御性返回 null。 */
    private static String bloodTypeTextOf(Integer code) {
        return code == null || code < 0 || code >= BLOOD_TYPE_TEXT.length ? null : BLOOD_TYPE_TEXT[code];
    }
}

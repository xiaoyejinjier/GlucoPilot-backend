package com.threadfit.glucopilot.profile.health.support;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.profile.health.constant.ProfileHealthConstant;

import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

/**
 * 出生日期解析、范围校验与年龄计算（服务端唯一权威）。
 * 前端 utils/birth-date.js 用同一算法做即时展示，最终以本类返回为准。
 *
 * 解析规则：
 * - 接受 YYYY-MM 与 YYYY-MM-DD 两种标准格式（前端负责把 /、年、月 等写法归一化）；
 * - YYYY-MM 按当月 1 日解析（生日月份到达当月即长一岁）；
 * - 不存在的日期（02-30、04-31、非闰年 02-29）与非法格式统一抛「请输入正确的日期」。
 */
public final class AgeCalculator {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private AgeCalculator() {
    }

    /**
     * 解析出生日期：空串/纯空白返回 null；非法或不存在的日期抛 BIZ_REJECTED。
     * YYYY-MM（7 字符）按当月 1 日解析，YYYY-MM-DD（10 字符）按完整日期解析。
     */
    public static LocalDate parse(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if (v.isEmpty()) {
            return null;
        }
        try {
            if (v.length() == 7) {
                return LocalDate.parse(v + "-01");
            }
            return LocalDate.parse(v);
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "请输入正确的日期");
        }
    }

    /**
     * 生日精度：YYYY-MM（7 字符）→ 0，YYYY-MM-DD（10 字符）→ 1。
     * 仅在 parse 成功（非 null）后调用，由服务端按 birthDate 格式派生。
     */
    public static int precisionOf(String value) {
        String v = value == null ? "" : value.trim();
        return v.length() == 7 ? 0 : 1;
    }

    /**
     * 范围校验：1900-01-01 ≤ date ≤ 今天。
     * 早于下限抛「请输入正确的日期」，晚于今天抛「出生日期不能晚于今天」。
     */
    public static void validateRange(LocalDate birth) {
        if (birth == null) {
            return;
        }
        if (birth.isBefore(ProfileHealthConstant.BIRTH_DATE_MIN)) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "请输入正确的日期");
        }
        if (birth.isAfter(today())) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "出生日期不能晚于今天");
        }
    }

    /**
     * 周岁计算；2/29 出生在非闰年按 3/1 长一岁（Period.between 的 LocalDate 语义自然处理）。
     */
    public static int computeAge(LocalDate birth) {
        return birth == null ? 0 : Period.between(birth, today()).getYears();
    }

    /**
     * 档案视图年龄：有出生日期以实时计算为权威，无生日回退库中 age 列（旧数据兼容），两者皆空返回 null。
     * 管理端档案/列表与 C 端 GET /users/me 共用本方法，避免多处口径漂移。
     */
    public static Integer resolveAge(LocalDate birth, Integer age) {
        // 不用三元表达式：int 与 Integer 混用会触发数值提升并拆箱，age 为 null 时 NPE
        if (birth != null) {
            return computeAge(birth);
        }
        return age;
    }

    private static LocalDate today() {
        return LocalDate.now(ZONE);
    }
}

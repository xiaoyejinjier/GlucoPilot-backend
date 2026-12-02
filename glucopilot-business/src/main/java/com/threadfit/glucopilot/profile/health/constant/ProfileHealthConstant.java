package com.threadfit.glucopilot.profile.health.constant;

import java.time.LocalDate;

/**
 * 健康档案与偏好设置的业务常量（值域边界、格式）。
 */
public final class ProfileHealthConstant {

    private ProfileHealthConstant() {
    }

    /** 确诊年月格式 YYYY-MM（对应 user_health.diagnosed_ym CHAR(7)，月校验 01–12）。 */
    public static final String DIAGNOSED_YM_PATTERN = "\\d{4}-(0[1-9]|1[0-2])";

    /** 年龄合法区间（0 表示新生儿；支持按出生日期派生，故下限放宽为 0）。 */
    public static final int AGE_MIN = 0;
    public static final int AGE_MAX = 150;

    /** 出生日期下限（早于该日期视为非法）。 */
    public static final LocalDate BIRTH_DATE_MIN = LocalDate.of(1900, 1, 1);

    /** 身高合法区间（cm）。 */
    public static final int HEIGHT_MIN = 50;
    public static final int HEIGHT_MAX = 250;

    /** 体重合法区间（kg，一位小数）。 */
    public static final String WEIGHT_MIN = "20.0";
    public static final String WEIGHT_MAX = "300.0";

    /** 目标血糖区间（mmol/L）。 */
    public static final String TARGET_MIN = "1.0";
    public static final String TARGET_MAX = "33.3";

    /** 血糖控制目标人群值域（0一般/1较严格/2较宽松/3妊娠期），与预测模块口径一致。 */
    public static final int GOAL_PROFILE_MIN = 0;
    public static final int GOAL_PROFILE_MAX = 3;

    /** 血型文案，下标即血型编码（0未知/1A/2B/3AB/4O）；C 端档案与管理端档案共用。 */
    private static final String[] BLOOD_TYPE_TEXT = {"未知", "A", "B", "AB", "O"};

    /** 按血型编码取展示文案；null（未填写）与越界编码均返回 null，不伪装成「未知」。 */
    public static String bloodTypeText(Integer code) {
        return code == null || code < 0 || code >= BLOOD_TYPE_TEXT.length
                ? null
                : BLOOD_TYPE_TEXT[code];
    }
}
package com.threadfit.glucopilot.device.adapter.support;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Set;

/** 非血糖体征指标闭集。 */
public final class VitalMetricTypes {

    public static final String BP = "BP";
    public static final String HR = "HR";
    public static final String SPO2 = "SPO2";
    public static final String WEIGHT = "WEIGHT";
    public static final String SLEEP = "SLEEP";

    public static final Set<String> ALL = Set.of(BP, HR, SPO2, WEIGHT, SLEEP);

    private VitalMetricTypes() {
    }

    public static String normalize(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "metricType 不能为空");
        }
        String code = raw.trim().toUpperCase(Locale.ROOT);
        if (!ALL.contains(code)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不支持的 metricType: " + raw);
        }
        return code;
    }
}

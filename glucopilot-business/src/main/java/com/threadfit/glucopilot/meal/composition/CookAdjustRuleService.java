package com.threadfit.glucopilot.meal.composition;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.threadfit.glucopilot.meal.composition.entity.MealCookAdjustRule;
import com.threadfit.glucopilot.meal.composition.mapper.MealCookAdjustRuleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 读取当前启用的做法调整规则。
 *
 * <p>语义与 {@code MealAnalysisSnapshotStore} 一致：任何 DB 异常吞掉并回退内置默认表，
 * 展示是主功能，规则表只是增强项。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CookAdjustRuleService {

    private final MealCookAdjustRuleMapper mapper;

    public CookAdjustRuleSet load() {
        try {
            List<MealCookAdjustRule> rows =
                    mapper.selectList(
                            new LambdaQueryWrapper<MealCookAdjustRule>()
                                    .eq(MealCookAdjustRule::getIsEnabled, 1));
            if (rows == null || rows.isEmpty()) {
                return CookAdjustRuleSet.defaults();
            }
            String version =
                    rows.stream()
                            .map(MealCookAdjustRule::getRuleVersion)
                            .filter(Objects::nonNull)
                            .max(String::compareTo)
                            .orElse(CookAdjustRuleSet.DEFAULT_VERSION);
            Map<String, CookAdjustRuleSet.Rule> map = new LinkedHashMap<>();
            for (MealCookAdjustRule row : rows) {
                if (!version.equals(row.getRuleVersion()) || row.getCookMethod() == null) {
                    continue;
                }
                map.put(
                        row.getCookMethod(),
                        new CookAdjustRuleSet.Rule(
                                row.getCookMethod(),
                                row.getOilG() == null ? BigDecimal.ZERO : row.getOilG(),
                                row.getKcalPerG() == null
                                        ? new BigDecimal("9.0")
                                        : row.getKcalPerG(),
                                row.getDilutedByWater() != null && row.getDilutedByWater() == 1,
                                row.getNote()));
            }
            if (map.isEmpty()) {
                return CookAdjustRuleSet.defaults();
            }
            return new CookAdjustRuleSet(version, Map.copyOf(map));
        } catch (RuntimeException e) {
            log.warn("读取做法调整规则失败，回退内置默认表", e);
            return CookAdjustRuleSet.defaults();
        }
    }
}

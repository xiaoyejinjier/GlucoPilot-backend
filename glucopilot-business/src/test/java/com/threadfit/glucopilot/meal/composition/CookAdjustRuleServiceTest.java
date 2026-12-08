package com.threadfit.glucopilot.meal.composition;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.threadfit.glucopilot.meal.composition.entity.MealCookAdjustRule;
import com.threadfit.glucopilot.meal.composition.mapper.MealCookAdjustRuleMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CookAdjustRuleServiceTest {

    @Mock
    private MealCookAdjustRuleMapper mapper;

    @InjectMocks
    private CookAdjustRuleService service;

    @BeforeAll
    static void initTableInfo() {
        // 纯单测无 MyBatis 容器，Lambda 包装器解析实体列需要手动注册 TableInfo
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), MealCookAdjustRule.class);
    }

    @Test
    void loadsOnlyLatestVersion() {
        when(mapper.selectList(any()))
                .thenReturn(
                        List.of(
                                row("炒", "8.0", "9.0", 0, "2026.12.1"),
                                row("炒", "10.0", "9.0", 0, "2026.11.1"),
                                row("蒸", "0.0", "9.0", 1, "2026.11.1")));

        CookAdjustRuleSet rules = service.load();

        // 最高版本胜出，旧版本行整体忽略
        assertEquals("2026.12.1", rules.version());
        assertEquals(new BigDecimal("8.0"), rules.find("炒").oilG());
        // 蒸只存在于旧版本，按未知做法处理（不提示含水）
        assertFalse(rules.find("蒸").dilutedByWater());
    }

    @Test
    void skipsNullCookMethodAndFillsMissingNumbers() {
        when(mapper.selectList(any()))
                .thenReturn(List.of(row(null, "8.0", "9.0", 0, "2026.12.1"), row("炒", null, null, 1, "2026.12.1")));

        CookAdjustRuleSet rules = service.load();

        assertFalse(rules.find(null).hasOil());
        CookAdjustRuleSet.Rule stirFry = rules.find("炒");
        assertEquals(BigDecimal.ZERO, stirFry.oilG());
        assertEquals(new BigDecimal("9.0"), stirFry.kcalPerG());
        assertTrue(stirFry.dilutedByWater());
    }

    @Test
    void fallsBackToDefaultsWhenTableEmpty() {
        when(mapper.selectList(any())).thenReturn(List.of());

        CookAdjustRuleSet rules = service.load();

        assertEquals(CookAdjustRuleSet.DEFAULT_VERSION, rules.version());
        assertEquals(new BigDecimal("8.0"), rules.find("炒").oilG());
    }

    @Test
    void fallsBackToDefaultsWhenAllRowsVersionMismatch() {
        // 只有 null 版本行：版本回退到默认值，行全部被过滤，最终走默认表
        when(mapper.selectList(any())).thenReturn(List.of(row("炒", "99.0", "9.0", 0, null)));

        CookAdjustRuleSet rules = service.load();

        assertEquals(new BigDecimal("8.0"), rules.find("炒").oilG());
    }

    @Test
    void fallsBackToDefaultsOnDbError() {
        when(mapper.selectList(any())).thenThrow(new IllegalStateException("db down"));

        CookAdjustRuleSet rules = service.load();

        assertEquals(CookAdjustRuleSet.DEFAULT_VERSION, rules.version());
        assertEquals(new BigDecimal("12.0"), rules.find("炸").oilG());
    }

    private static MealCookAdjustRule row(
            String cookMethod, String oilG, String kcalPerG, int dilutedByWater, String version) {
        MealCookAdjustRule row = new MealCookAdjustRule();
        row.setCookMethod(cookMethod);
        row.setOilG(oilG == null ? null : new BigDecimal(oilG));
        row.setKcalPerG(kcalPerG == null ? null : new BigDecimal(kcalPerG));
        row.setDilutedByWater(dilutedByWater);
        row.setRuleVersion(version);
        row.setIsEnabled(1);
        return row;
    }
}

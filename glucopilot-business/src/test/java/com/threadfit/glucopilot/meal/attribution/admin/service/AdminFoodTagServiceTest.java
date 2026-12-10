package com.threadfit.glucopilot.meal.attribution.admin.service;

import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.meal.attribution.admin.dto.AdminFoodTagDtos;
import com.threadfit.glucopilot.meal.attribution.entity.FoodTag;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodTagMapper;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodTagRelMapper;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodTagUsage;
import com.threadfit.glucopilot.meal.suitability.mapper.FoodSuitabilityRuleMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 标签字典维护的约束单测：内置编码、被引用编码、编码只读与文案占位符。
 * <p>这些规则一旦放松，会出现「删掉内置编码导致小程序归因缺项」「改了编码让历史关联失联」，
 * 因此单独锁住。
 */
@ExtendWith(MockitoExtension.class)
class AdminFoodTagServiceTest {

    @Mock private FoodTagMapper foodTagMapper;
    @Mock private FoodTagRelMapper foodTagRelMapper;
    @Mock private FoodSuitabilityRuleMapper ruleMapper;

    @InjectMocks private AdminFoodTagService service;

    private static FoodTag tag(String code, int enabled) {
        FoodTag tag = new FoodTag();
        tag.setId(1L);
        tag.setTagCode(code);
        tag.setTagName("测试标签");
        tag.setTagGroup("SUGAR");
        tag.setDirection("RISK");
        tag.setPriority(100);
        tag.setIsEnabled(enabled);
        return tag;
    }

    @Test
    void deleteRejectsBuiltInCode() {
        when(foodTagMapper.selectById(1L)).thenReturn(tag("ADDED_SUGAR", 1));

        BizException error = assertThrows(BizException.class, () -> service.delete(1L));
        assertTrue(error.getMessage().contains("内置标签编码不允许删除"));
    }

    @Test
    void deleteRejectsTagStillReferenced() {
        when(foodTagMapper.selectById(1L)).thenReturn(tag("SPICY_OIL", 1));
        FoodTagUsage usage = new FoodTagUsage();
        usage.setTagCode("SPICY_OIL");
        usage.setFoodCount(3L);
        when(foodTagRelMapper.selectFoodCounts()).thenReturn(List.of(usage));

        BizException error = assertThrows(BizException.class, () -> service.delete(1L));
        assertTrue(error.getMessage().contains("仍被 3 个食物引用"));
    }

    @Test
    void createRejectsInvalidCodeFormat() {
        AdminFoodTagDtos.FoodTagCreateRequest req = new AdminFoodTagDtos.FoodTagCreateRequest();
        req.setTagCode("spicy oil");
        req.setTagName("辛辣油");
        req.setTagGroup("SUGAR");
        req.setDirection("RISK");
        req.setPriority(100);

        BizException error = assertThrows(BizException.class, () -> service.create(req));
        assertTrue(error.getMessage().contains("标签编码只能是"));
    }

    @Test
    void createRejectsDuplicatedCodeIncludingDeletedRows() {
        AdminFoodTagDtos.FoodTagCreateRequest req = new AdminFoodTagDtos.FoodTagCreateRequest();
        req.setTagCode("SPICY_OIL");
        req.setTagName("辛辣油");
        req.setTagGroup("SUGAR");
        req.setDirection("RISK");
        req.setPriority(100);
        when(foodTagMapper.countByCodeIncludingDeleted("SPICY_OIL")).thenReturn(1L);

        BizException error = assertThrows(BizException.class, () -> service.create(req));
        assertEquals("标签编码已存在", error.getMessage());
    }

    @Test
    void updateRejectsCodeChange() {
        when(foodTagMapper.selectById(1L)).thenReturn(tag("SPICY_OIL", 0));
        AdminFoodTagDtos.FoodTagUpdateRequest req = new AdminFoodTagDtos.FoodTagUpdateRequest();
        req.setTagCode("OTHER_CODE");
        req.setTagName("辛辣油");
        req.setPriority(100);

        BizException error = assertThrows(BizException.class, () -> service.update(1L, req));
        assertTrue(error.getMessage().contains("编码创建后不可修改"));
    }

    @Test
    void updateRejectsCopyTplWithoutPlaceholder() {
        when(foodTagMapper.selectById(1L)).thenReturn(tag("SPICY_OIL", 0));
        when(foodTagMapper.selectCount(any())).thenReturn(0L);
        AdminFoodTagDtos.FoodTagUpdateRequest req = new AdminFoodTagDtos.FoodTagUpdateRequest();
        req.setTagName("辛辣油");
        req.setPriority(100);
        req.setCopyTpl("含辛辣油，注意用油量");

        BizException error = assertThrows(BizException.class, () -> service.update(1L, req));
        assertTrue(error.getMessage().contains("{foodNames}"));
    }

    @Test
    void enablingRiskTagWithoutTierIsRejected() {
        when(foodTagMapper.selectById(1L)).thenReturn(tag("SPICY_OIL", 0));
        when(foodTagMapper.selectCount(any())).thenReturn(0L);
        // 没有任何启用规则版本 → 风险标签拿不到档位，必须拒绝启用
        when(ruleMapper.selectList(any())).thenReturn(List.of());
        AdminFoodTagDtos.FoodTagUpdateRequest req = new AdminFoodTagDtos.FoodTagUpdateRequest();
        req.setTagName("辛辣油");
        req.setPriority(100);
        req.setEnabled(true);

        BizException error = assertThrows(BizException.class, () -> service.update(1L, req));
        assertTrue(error.getMessage().contains("风险类标签必须配置适食档位"));
    }
}

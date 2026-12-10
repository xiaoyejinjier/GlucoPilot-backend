package com.threadfit.glucopilot.meal.attribution.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.meal.attribution.admin.dto.AdminFoodTagDtos;
import com.threadfit.glucopilot.meal.attribution.entity.FoodTag;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodTagMapper;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodTagRelMapper;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodTagUsage;
import com.threadfit.glucopilot.meal.suitability.entity.FoodSuitabilityRule;
import com.threadfit.glucopilot.meal.suitability.mapper.FoodSuitabilityRuleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 管理端成分属性标签字典业务层（方案 §5 二期 / §6 三期）。
 *
 * <p>核心约束：
 * <ul>
 *   <li>tag_code 创建后不可修改；新编码格式 {@code ^[A-Z][A-Z0-9_]{2,28}$}
 *       （{@code TAG_} + 28 位正好贴合 rule_code VARCHAR(32)）；</li>
 *   <li>内置六个编码禁止删除，只能停用；被食物引用的标签也不允许删除；</li>
 *   <li>标签优先级与 {@code TAG_<code>} 规则的优先级的同步，只在「最新启用版本」上生效，
 *       避免历史版本被就地改写；</li>
 *   <li>新建 RISK 标签必须配置适食档位才能启用；NEUTRAL/POSITIVE 可只做归因。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminFoodTagService {

    /** 内置编码：禁止删除，只能停用（V128 种子）。 */
    private static final Set<String> BUILT_IN =
            Set.of("ADDED_SUGAR", "REFINED_CARB", "HIGH_STARCH_VEG", "FRIED", "HIGH_FAT_PROTEIN", "FIBER");

    /** 与 V137 的 CHECK 约束保持一致：TAG_ 前缀 + 最多 28 位，合计不超过 rule_code(32)。 */
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{2,28}$");

    private static final Set<String> GROUPS = Set.of("CARB_QUALITY", "SUGAR", "FAT_PROTEIN", "FIBER");
    private static final Set<String> DIRECTIONS = Set.of("RISK", "NEUTRAL", "POSITIVE");
    private static final Set<String> TIERS = Set.of("LOW", "MODERATE", "HIGH");

    /** 归因文案占位符，缺失时无法替换成成分名，故强制包含。 */
    private static final String FOOD_NAMES_PLACEHOLDER = "{foodNames}";

    private final FoodTagMapper foodTagMapper;
    private final FoodTagRelMapper foodTagRelMapper;
    private final FoodSuitabilityRuleMapper ruleMapper;

    /** 字典列表：默认隐藏停用项，管理端编辑弹窗需要看到全部时传 includeDisabled=true。 */
    public List<AdminFoodTagDtos.FoodTagItem> list(boolean includeDisabled) {
        List<FoodTag> tags = foodTagMapper.selectList(new LambdaQueryWrapper<FoodTag>()
                .orderByAsc(FoodTag::getPriority)
                .orderByAsc(FoodTag::getId));
        Map<String, Long> counts = foodCounts();
        Map<String, FoodSuitabilityRule> rules = currentTagRules();

        List<AdminFoodTagDtos.FoodTagItem> items = new ArrayList<>();
        for (FoodTag tag : tags) {
            if (!includeDisabled && !Integer.valueOf(1).equals(tag.getIsEnabled())) {
                continue;
            }
            items.add(toItem(tag, counts, rules));
        }
        return items;
    }

    /** 二期：改名 / 排序 / 文案 / 启停；编码与分组方向只读。 */
    @Transactional
    public AdminFoodTagDtos.FoodTagItem update(Long id, AdminFoodTagDtos.FoodTagUpdateRequest req) {
        FoodTag tag = requireTag(id);
        if (StringUtils.hasText(req.getTagCode()) && !tag.getTagCode().equals(req.getTagCode().trim())) {
            // 编码是关联表与规则表的外键语义，改了会直接让历史归因失联。
            throw new BizException(ErrorCode.BIZ_REJECTED, "标签编码创建后不可修改");
        }

        String name = req.getTagName().trim();
        if (name.isEmpty()) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "标签名称不能为空");
        }
        long sameName = foodTagMapper.selectCount(new LambdaQueryWrapper<FoodTag>()
                .eq(FoodTag::getTagName, name)
                .ne(FoodTag::getId, id));
        if (sameName > 0) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "标签名称已存在");
        }

        String copyTpl = normalizeCopyTpl(req.getCopyTpl());
        boolean enabling = Boolean.TRUE.equals(req.getEnabled());
        if (enabling && Boolean.FALSE.equals(isEnabled(tag))) {
            ensureEnableAllowed(tag.getTagCode(), tag.getDirection(), null);
        }

        tag.setTagName(name);
        tag.setPriority(requirePriority(req.getPriority()));
        tag.setCopyTpl(copyTpl);
        if (req.getEnabled() != null) {
            tag.setIsEnabled(req.getEnabled() ? 1 : 0);
        }
        foodTagMapper.updateById(tag);

        // 字典排序与判定顺序必须同步，否则会出现「列表里 A 在前、归因里 B 先命中」。
        syncRulePriority(tag.getTagCode(), tag.getPriority());
        return toItem(requireTag(id), foodCounts(), currentTagRules());
    }

    /** 三期：新建编码；默认停用，需显式传 enabled=true。 */
    @Transactional
    public AdminFoodTagDtos.FoodTagItem create(AdminFoodTagDtos.FoodTagCreateRequest req) {
        String code = req.getTagCode() == null ? "" : req.getTagCode().trim();
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new BizException(ErrorCode.BIZ_REJECTED,
                    "标签编码只能是大写字母、数字、下划线，且以字母开头（3~28 位）");
        }
        if (foodTagMapper.countByCodeIncludingDeleted(code) > 0) {
            // 已删除标签仍占用 uk_ft_code，直接 insert 会抛数据库唯一键异常。
            throw new BizException(ErrorCode.BIZ_REJECTED, "标签编码已存在");
        }
        String group = req.getTagGroup().trim().toUpperCase();
        if (!GROUPS.contains(group)) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "标签分组不合法：" + group);
        }
        String direction = req.getDirection().trim().toUpperCase();
        if (!DIRECTIONS.contains(direction)) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "标签方向不合法：" + direction);
        }
        String name = req.getTagName().trim();
        long sameName = foodTagMapper.selectCount(new LambdaQueryWrapper<FoodTag>()
                .eq(FoodTag::getTagName, name));
        if (sameName > 0) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "标签名称已存在");
        }
        String tier = normalizeTier(req.getSuitabilityTier());
        boolean enabling = Boolean.TRUE.equals(req.getEnabled());
        if (enabling) {
            ensureEnableAllowed(code, direction, tier);
        }

        FoodTag tag = new FoodTag();
        tag.setTagCode(code);
        tag.setTagName(name);
        tag.setTagGroup(group);
        tag.setDirection(direction);
        tag.setPriority(requirePriority(req.getPriority()));
        tag.setCopyTpl(normalizeCopyTpl(req.getCopyTpl()));
        // 新建默认停用：编码刚建出来还没被任何食物引用，直接启用没有意义也难回滚。
        tag.setIsEnabled(enabling ? 1 : 0);
        foodTagMapper.insert(tag);

        if (tier != null) {
            upsertRule(code, tier, req.getSuitabilityAdviceText(), tag.getPriority());
        }
        return toItem(requireTag(tag.getId()), foodCounts(), currentTagRules());
    }

    /** 三期：删除编码。内置编码与被引用标签不允许删除。 */
    @Transactional
    public void delete(Long id) {
        FoodTag tag = requireTag(id);
        if (BUILT_IN.contains(tag.getTagCode())) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "内置标签编码不允许删除，请改为停用");
        }
        Long used = foodCounts().getOrDefault(tag.getTagCode(), 0L);
        if (used > 0) {
            throw new BizException(ErrorCode.BIZ_REJECTED,
                    "该标签仍被 " + used + " 个食物引用，请先取消关联或改为停用");
        }
        // BaseEntity 带 @TableLogic，删除即软删；规则行同步停用，避免规则表残留死规则。
        foodTagMapper.deleteById(id);
        disableRules(tag.getTagCode());
    }

    /** 三期：标签→适食档位映射；tier 为空表示停用该标签的判定。 */
    @Transactional
    public AdminFoodTagDtos.FoodTagItem saveSuitability(Long id,
                                                        AdminFoodTagDtos.FoodTagSuitabilityRequest req) {
        FoodTag tag = requireTag(id);
        String tier = normalizeTier(req.getTier());
        if (tier == null) {
            disableRules(tag.getTagCode());
        } else {
            upsertRule(tag.getTagCode(), tier, req.getAdviceText(), tag.getPriority());
        }
        return toItem(tag, foodCounts(), currentTagRules());
    }

    /** 将实体组装成管理端行；{@code rules} 只含最新启用版本的 TAG 规则。 */
    private AdminFoodTagDtos.FoodTagItem toItem(FoodTag tag, Map<String, Long> counts,
                                                Map<String, FoodSuitabilityRule> rules) {
        FoodSuitabilityRule rule = rules.get(tag.getTagCode());
        return AdminFoodTagDtos.FoodTagItem.builder()
                .id(tag.getId())
                .tagCode(tag.getTagCode())
                .tagName(tag.getTagName())
                .tagGroup(tag.getTagGroup())
                .direction(tag.getDirection())
                .priority(tag.getPriority())
                .copyTpl(tag.getCopyTpl())
                .enabled(Integer.valueOf(1).equals(tag.getIsEnabled()))
                .foodCount(counts.getOrDefault(tag.getTagCode(), 0L))
                .suitabilityTier(rule == null ? null : rule.getTier())
                .suitabilityAdviceText(rule == null ? null : rule.getAdviceText())
                .builtIn(BUILT_IN.contains(tag.getTagCode()))
                .build();
    }

    /** tag_code → 引用食物数（只统计未删除食物）。 */
    private Map<String, Long> foodCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (FoodTagUsage usage : foodTagRelMapper.selectFoodCounts()) {
            counts.put(usage.getTagCode(), usage.getFoodCount() == null ? 0L : usage.getFoodCount());
        }
        return counts;
    }

    /** 最新启用版本的 TAG 规则：档位按版本走，管理端只编辑当前生效的那一份。 */
    private Map<String, FoodSuitabilityRule> currentTagRules() {
        List<FoodSuitabilityRule> enabled = ruleMapper.selectList(Wrappers.<FoodSuitabilityRule>lambdaQuery()
                .eq(FoodSuitabilityRule::getIsEnabled, 1));
        String version = latestVersion(enabled);
        Map<String, FoodSuitabilityRule> rules = new LinkedHashMap<>();
        if (version == null) {
            return rules;
        }
        for (FoodSuitabilityRule rule : enabled) {
            if (version.equals(rule.getRuleVersion())
                    && "TAG".equals(rule.getMetric())
                    && rule.getTagCode() != null) {
                rules.putIfAbsent(rule.getTagCode(), rule);
            }
        }
        return rules;
    }

    /** 版本比较用字符串最大值，与 MealSuitabilityServiceImpl.resolveRuleVersion 保持一致。 */
    private static String latestVersion(List<FoodSuitabilityRule> rules) {
        return rules.stream()
                .map(FoodSuitabilityRule::getRuleVersion)
                .filter(Objects::nonNull)
                .max(String::compareTo)
                .orElse(null);
    }

    /**
     * 启用前校验：新建的 RISK 标签必须已有档位，否则「打了标却不改判定」会让风险标签形同虚设。
     * 内置六个编码历史既定口径不变，不受此限制。
     */
    private void ensureEnableAllowed(String code, String direction, String tierFromRequest) {
        if (BUILT_IN.contains(code) || !"RISK".equals(direction)) {
            return;
        }
        if (tierFromRequest != null) {
            return;
        }
        if (currentTagRules().get(code) == null) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "风险类标签必须配置适食档位后才能启用");
        }
    }

    /** 新增或更新当前启用版本里的 TAG 规则。 */
    private void upsertRule(String code, String tier, String adviceText, Integer tagPriority) {
        String version = latestVersion(ruleMapper.selectList(Wrappers.<FoodSuitabilityRule>lambdaQuery()
                .eq(FoodSuitabilityRule::getIsEnabled, 1)));
        if (version == null) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "当前没有启用中的规则版本，无法配置适食档位");
        }
        String ruleCode = "TAG_" + code;
        FoodSuitabilityRule existing = ruleMapper.selectOne(Wrappers.<FoodSuitabilityRule>lambdaQuery()
                .eq(FoodSuitabilityRule::getRuleCode, ruleCode)
                .eq(FoodSuitabilityRule::getRuleVersion, version)
                .last("LIMIT 1"));
        if (existing == null) {
            FoodSuitabilityRule rule = new FoodSuitabilityRule();
            rule.setRuleCode(ruleCode);
            rule.setMetric("TAG");
            rule.setScope("ITEM");
            rule.setTagCode(code);
            rule.setTier(tier);
            rule.setAdviceText(StringUtils.hasText(adviceText) ? adviceText.trim() : null);
            rule.setPriority(tagPriority);
            rule.setRuleVersion(version);
            rule.setIsEnabled(1);
            ruleMapper.insert(rule);
            return;
        }
        existing.setTier(tier);
        existing.setAdviceText(StringUtils.hasText(adviceText) ? adviceText.trim() : null);
        existing.setPriority(tagPriority);
        existing.setIsEnabled(1);
        ruleMapper.updateById(existing);
    }

    /** 停用某标签的全部 TAG 规则（全版本），删除/取消档位时调用。 */
    private void disableRules(String code) {
        ruleMapper.update(null, Wrappers.<FoodSuitabilityRule>lambdaUpdate()
                .eq(FoodSuitabilityRule::getRuleCode, "TAG_" + code)
                .set(FoodSuitabilityRule::getIsEnabled, 0));
    }

    /** 同步最新启用版本里的规则优先级；版本内没有该规则时什么也不做。 */
    private void syncRulePriority(String code, Integer priority) {
        String version = latestVersion(ruleMapper.selectList(Wrappers.<FoodSuitabilityRule>lambdaQuery()
                .eq(FoodSuitabilityRule::getIsEnabled, 1)));
        if (version == null) {
            return;
        }
        ruleMapper.update(null, Wrappers.<FoodSuitabilityRule>lambdaUpdate()
                .eq(FoodSuitabilityRule::getRuleCode, "TAG_" + code)
                .eq(FoodSuitabilityRule::getRuleVersion, version)
                .set(FoodSuitabilityRule::getPriority, priority));
    }

    private static String normalizeTier(String tier) {
        if (!StringUtils.hasText(tier)) {
            return null;
        }
        String value = tier.trim().toUpperCase();
        if (!TIERS.contains(value)) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "适食档位只能是 LOW / MODERATE / HIGH");
        }
        return value;
    }

    /** 文案模板：空串转 null；非空必须含 {foodNames}，否则替换后是死文案。 */
    private static String normalizeCopyTpl(String copyTpl) {
        if (!StringUtils.hasText(copyTpl)) {
            return null;
        }
        String value = copyTpl.trim();
        if (!value.contains(FOOD_NAMES_PLACEHOLDER)) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "归因文案必须包含 {foodNames} 占位符");
        }
        return value;
    }

    private static Integer requirePriority(Integer priority) {
        if (priority == null || priority < 1 || priority > 9999) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "优先级必须在 1~9999 之间");
        }
        return priority;
    }

    private static Boolean isEnabled(FoodTag tag) {
        return Integer.valueOf(1).equals(tag.getIsEnabled());
    }

    /** 查询标签；不存在时抛 404。 */
    private FoodTag requireTag(Long id) {
        FoodTag tag = foodTagMapper.selectById(id);
        if (tag == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "标签不存在");
        }
        return tag;
    }
}

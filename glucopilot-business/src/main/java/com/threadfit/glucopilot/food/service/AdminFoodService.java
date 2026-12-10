package com.threadfit.glucopilot.food.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.api.PageQuery;
import com.threadfit.glucopilot.common.api.PageResult;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.model.BaseEntity;
import com.threadfit.glucopilot.common.mybatis.SoftDeletes;
import com.threadfit.glucopilot.food.dto.AdminFoodDtos;
import com.threadfit.glucopilot.food.entity.FoodCategory;
import com.threadfit.glucopilot.food.entity.FoodNutrition;
import com.threadfit.glucopilot.food.mapper.FoodCategoryMapper;
import com.threadfit.glucopilot.food.mapper.FoodNutritionMapper;
import com.threadfit.glucopilot.meal.attribution.entity.FoodTag;
import com.threadfit.glucopilot.meal.attribution.entity.FoodTagRel;
import com.threadfit.glucopilot.meal.attribution.mapper.FoodTagRelMapper;
import com.threadfit.glucopilot.meal.attribution.service.FoodTagCatalog;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 管理后台食品营养库业务层。
 *
 * <p>负责食品分类和食品的查询、新增、修改与逻辑删除，并集中处理 “分类必须存在”“分类下有食品时不能删除”等业务规则。写操作使用事务， 确保一次业务操作要么全部成功，要么全部回滚。
 */
@Service
@RequiredArgsConstructor
public class AdminFoodService {

    /** 管理端列表展示修改时间时使用的格式。 */
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 访问 food_category 表。 */
    private final FoodCategoryMapper foodCategoryMapper;

    /** 访问 food_nutrition 表。 */
    private final FoodNutritionMapper foodNutritionMapper;

    /** 分类或食品修改成功时，在同一数据库事务中切换缓存版本。 */
    private final FoodCatalogCache cache;

    /** 食物↔属性标签关联；关联表无软删语义，删除一律走手写 DELETE。 */
    private final FoodTagRelMapper foodTagRelMapper;

    /** 标签字典只读视图：列表回显名称与保存前校验编码都从这里取。 */
    private final FoodTagCatalog foodTagCatalog;

    /** 查询全部未逻辑删除分类，并转换成管理端分类 DTO。 */
    public List<AdminFoodDtos.FoodCategoryItem> listCategories() {
        return foodCategoryMapper
                .selectList(
                        new LambdaQueryWrapper<FoodCategory>()
                                .orderByAsc(FoodCategory::getSortNo)
                                .orderByAsc(FoodCategory::getId))
                .stream()
                .map(
                        c ->
                                AdminFoodDtos.FoodCategoryItem.builder()
                                        .id(c.getId())
                                        .name(c.getCategoryName())
                                        .image(c.getImageUrl() == null ? "" : c.getImageUrl())
                                        .sort(c.getSortNo())
                                        .build())
                .toList();
    }

    /** 新增或修改食品分类。 请求没有 id 时执行新增；请求带 id 时先确认分类存在，再执行修改。 */
    @Transactional
    public AdminFoodDtos.FoodCategoryItem saveCategory(AdminFoodDtos.FoodCategorySaveRequest req) {
        // 新增时创建空 Entity；修改时读取原数据，避免修改不存在的分类。
        FoodCategory row = req.getId() == null ? new FoodCategory() : requireCategory(req.getId());

        // 去除分类名称首尾空格，排序未填写时按 0 处理。
        row.setCategoryName(req.getName().trim());
        if (req.getImage() != null) {
            row.setImageUrl(req.getImage().trim());
        }
        row.setSortNo(req.getSort() == null ? 0 : req.getSort());

        // 新分类默认启用；修改时保留原来的启用状态。
        if (row.getIsEnabled() == null) {
            row.setIsEnabled(1);
        }

        // 根据是否存在 id 选择 INSERT 或 UPDATE。
        if (req.getId() == null) {
            foodCategoryMapper.insert(row);
        } else {
            foodCategoryMapper.updateById(row);
        }

        // 回读持久化结果，不能把仅存在于内存中的图片值当成保存成功。
        FoodCategory saved = requireCategory(row.getId());
        if (req.getImage() != null && !req.getImage().trim().equals(saved.getImageUrl())) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "分类图片保存校验失败，请重试");
        }
        cache.advanceCatalogVersion();
        return AdminFoodDtos.FoodCategoryItem.builder()
                .id(saved.getId())
                .name(saved.getCategoryName())
                .image(saved.getImageUrl() == null ? "" : saved.getImageUrl())
                .sort(saved.getSortNo())
                .build();
    }

    /** 逻辑删除食品分类。 分类下仍存在食品时拒绝删除，避免食品记录失去有效分类。 */
    @Transactional
    public void removeCategory(Long id) {
        // MyBatis-Plus 自动忽略已经逻辑删除的食品。
        long used =
                foodNutritionMapper.selectCount(
                        new LambdaQueryWrapper<FoodNutrition>()
                                .eq(FoodNutrition::getCategoryId, id));
        if (used > 0) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "该分类下仍有食物，请先移动或删除食物");
        }
        // 同时写入 is_deleted、deleted_at、deleted_by，满足数据库审计约束。
        softDelete(
                foodCategoryMapper,
                requireCategory(id).getId(),
                FoodCategory::getId,
                FoodCategory::getIsDeleted,
                FoodCategory::getDeletedAt,
                FoodCategory::getDeletedBy);
        cache.advanceCatalogVersion();
    }

    /** 查询全部未删除食品，并补充分类名称和管理端展示字段。 */
    public List<AdminFoodDtos.FoodItem> listFoods() {
        // 先构造分类名称映射，避免每转换一条食品就查询一次分类表。
        Map<Long, String> catNames =
                foodCategoryMapper.selectList(null).stream()
                        .collect(
                                Collectors.toMap(
                                        FoodCategory::getId,
                                        FoodCategory::getCategoryName,
                                        (a, b) -> a));

        // 新创建的食品排在前面，再逐条转换为管理端 DTO。
        List<AdminFoodDtos.FoodItem> items = foodNutritionMapper
                .selectList(
                        new LambdaQueryWrapper<FoodNutrition>().orderByDesc(FoodNutrition::getId))
                .stream()
                .map(f -> toFood(f, catNames))
                .collect(Collectors.toCollection(ArrayList::new));
        attachTags(items);
        return items;
    }

    /** 按管理端筛选条件分页查询食品。筛选和分页均在数据库执行，避免管理端 先拉取固定数量的数据后遗漏记录。 */
    public PageResult<AdminFoodDtos.FoodItem> pageFoods(
            Long categoryId,
            String keyword,
            Boolean enabled,
            Boolean pendingReview,
            String tagCode,
            PageQuery query) {
        // 标签筛选走 EXISTS 子查询：食物与标签是多对多，直接 JOIN 会让分页 total 重复计数。
        boolean hasTag = StringUtils.hasText(tagCode);
        LambdaQueryWrapper<FoodNutrition> wrapper =
                new LambdaQueryWrapper<FoodNutrition>()
                        .eq(categoryId != null, FoodNutrition::getCategoryId, categoryId)
                        .like(
                                StringUtils.hasText(keyword),
                                FoodNutrition::getFoodName,
                                StringUtils.hasText(keyword) ? keyword.trim() : null)
                        .eq(
                                enabled != null,
                                FoodNutrition::getShelfStatus,
                                enabled == null ? null : (enabled ? 1 : 0))
                        .eq(
                                Boolean.TRUE.equals(pendingReview),
                                FoodNutrition::getNutritionSource,
                                "AI_ESTIMATE")
                        .eq(Boolean.TRUE.equals(pendingReview), FoodNutrition::getShelfStatus, 0)
                        .exists(
                                hasTag,
                                "SELECT 1 FROM food_tag_rel r WHERE r.food_id = food_nutrition.id"
                                        + " AND r.tag_code = {0} AND r.is_deleted = 0",
                                hasTag ? tagCode.trim() : null)
                        .orderByDesc(FoodNutrition::getId);

        Page<FoodNutrition> page =
                foodNutritionMapper.selectPage(
                        new Page<>(query.getPageNum(), query.getPageSize()), wrapper);
        Map<Long, String> catNames =
                foodCategoryMapper.selectList(null).stream()
                        .collect(
                                Collectors.toMap(
                                        FoodCategory::getId,
                                        FoodCategory::getCategoryName,
                                        (a, b) -> a));
        List<AdminFoodDtos.FoodItem> records =
                page.getRecords().stream()
                        .map(food -> toFood(food, catNames))
                        .collect(Collectors.toCollection(ArrayList::new));
        attachTags(records);
        return PageResult.of(page.getCurrent(), page.getSize(), page.getTotal(), records);
    }

    /** 新增或修改食品。 请求没有 id 时新增；请求带 id 时修改现有食品。 */
    @Transactional
    public AdminFoodDtos.FoodItem saveFood(AdminFoodDtos.FoodSaveRequest req) {
        // 食品必须属于一个真实存在、未删除的分类。
        FoodCategory cat = requireCategory(req.getCategoryId());

        // 新增时创建新 Entity；修改时读取旧记录。
        FoodNutrition row = req.getId() == null ? new FoodNutrition() : requireFood(req.getId());

        // 将管理端请求字段映射到数据库实体。
        row.setFoodName(req.getName().trim());
        row.setCategoryId(cat.getId());

        // 当前兼容规则：分类 ID 1~9 直接作为编码，大于 9 时归入“其他”编码 9。
        row.setCategoryCode(cat.getId().intValue() <= 9 ? cat.getId().intValue() : 9);

        // 营养值未填写时按 0 保存，GI 允许为空。
        row.setCarbsPer100g(req.getCarbs() == null ? BigDecimal.ZERO : req.getCarbs());
        row.setCaloriesPer100g(req.getCal() == null ? BigDecimal.ZERO : req.getCal());
        row.setGiValue(req.getGi());

        // 省略图片表示不更换；管理端显示用兜底图片不能替代原来源照片。
        if (req.getImage() != null) row.setImageUrl(req.getImage());

        // enabled 明确为 false 时下架，其余情况默认上架。
        row.setShelfStatus(Boolean.FALSE.equals(req.getEnabled()) ? 0 : 1);
        if (row.getNutritionSource() == null) row.setNutritionSource("MANUAL");
        if (Boolean.TRUE.equals(req.getEnabled())
                && "AI_ESTIMATE".equals(row.getNutritionSource())) {
            row.setNutritionSource("AI_REVIEWED");
        }

        // 根据 id 是否存在选择 INSERT 或 UPDATE。
        if (req.getId() == null) {
            foodNutritionMapper.insert(row);
        } else {
            foodNutritionMapper.updateById(row);
        }

        // 重新读取保存结果，确保返回值包含数据库自动填充的审计字段。
        FoodNutrition saved = requireFood(row.getId());

        // 标签：null 表示本次不修改（例如只改营养值），空数组表示清空，非空为全量替换。
        if (req.getTagCodes() != null) {
            replaceTags(saved.getId(), req.getTagCodes());
        }

        cache.advanceCatalogVersion();
        List<AdminFoodDtos.FoodItem> items =
                new ArrayList<>(List.of(toFood(saved, Map.of(cat.getId(), cat.getCategoryName()))));
        attachTags(items);
        return items.get(0);
    }

    /** 逻辑删除指定食品，并记录删除时间和操作人。 */
    @Transactional
    public void removeFood(Long id) {
        FoodNutrition row = requireFood(id);
        softDelete(
                foodNutritionMapper,
                row.getId(),
                FoodNutrition::getId,
                FoodNutrition::getIsDeleted,
                FoodNutrition::getDeletedAt,
                FoodNutrition::getDeletedBy);
        // 关联表没有软删语义：食物删掉后必须物理清理，否则标签使用数会虚高。
        foodTagRelMapper.deleteByFoodId(row.getId());
        cache.advanceCatalogVersion();
    }

    /**
     * 全量替换某个食物的标签关联。
     *
     * <p>唯一键 {@code (food_id, tag_code)} 不含 is_deleted，所以「取消后再加回」必须物理删除旧行，
     * 这里只走手写 DELETE，绝不使用 MyBatis-Plus 内置 delete（会被 @TableLogic 改写成软删）。
     */
    private void replaceTags(Long foodId, List<String> tagCodes) {
        FoodTagCatalog.Snapshot snapshot = foodTagCatalog.load();
        // 去空白、去重；允许已停用编码，便于保留历史归属。
        Set<String> desired = new LinkedHashSet<>();
        for (String code : tagCodes) {
            if (StringUtils.hasText(code)) {
                desired.add(code.trim());
            }
        }
        for (String code : desired) {
            if (!snapshot.byCode().containsKey(code)) {
                throw new BizException(ErrorCode.BIZ_REJECTED, "标签不存在：" + code);
            }
        }

        Set<String> current = new LinkedHashSet<>();
        for (FoodTagRel rel : foodTagRelMapper.selectByFoodIds(List.of(foodId))) {
            current.add(rel.getTagCode());
        }

        // 差集：先删后插，避免同一事务内撞唯一键。
        for (String code : current) {
            if (!desired.contains(code)) {
                foodTagRelMapper.deleteByFoodIdAndTag(foodId, code);
            }
        }
        for (String code : desired) {
            if (!current.contains(code)) {
                FoodTagRel rel = new FoodTagRel();
                rel.setFoodId(foodId);
                rel.setTagCode(code);
                // 人工打标：来源固定 MANUAL，置信度 100（自动识别为 80，见方案 §3.3）。
                rel.setSource("MANUAL");
                rel.setConfidenceLevel(100);
                foodTagRelMapper.insert(rel);
            }
        }
    }

    /** 给一批食物补齐标签字段：一次查关联、一次查字典，避免逐条查询造成 N+1。 */
    private void attachTags(List<AdminFoodDtos.FoodItem> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        List<Long> foodIds = items.stream().map(AdminFoodDtos.FoodItem::getId).toList();
        Map<Long, List<String>> codesByFood = new LinkedHashMap<>();
        for (FoodTagRel rel : foodTagRelMapper.selectByFoodIds(foodIds)) {
            codesByFood.computeIfAbsent(rel.getFoodId(), k -> new ArrayList<>()).add(rel.getTagCode());
        }
        FoodTagCatalog.Snapshot snapshot = foodTagCatalog.load();
        for (AdminFoodDtos.FoodItem item : items) {
            List<String> codes = codesByFood.getOrDefault(item.getId(), List.of());
            item.setTagCodes(codes);
            List<AdminFoodDtos.FoodTagBrief> briefs = new ArrayList<>(codes.size());
            for (String code : codes) {
                FoodTag tag = snapshot.byCode().get(code);
                briefs.add(
                        AdminFoodDtos.FoodTagBrief.builder()
                                .tagCode(code)
                                .tagName(tag == null ? code : tag.getTagName())
                                .direction(tag == null ? "" : tag.getDirection())
                                // 字典里找不到说明编码已被物理清理，按停用灰显
                                .enabled(tag != null && Integer.valueOf(1).equals(tag.getIsEnabled()))
                                .build());
            }
            item.setTags(briefs);
        }
    }

    /** 对分类和食品复用同一套逻辑删除方法。 SFunction 参数告诉公共工具每个审计字段对应哪个 Java getter。 */
    private static <T extends BaseEntity> void softDelete(
            BaseMapper<T> mapper,
            Long id,
            SFunction<T, ?> idGetter,
            SFunction<T, Integer> isDeletedGetter,
            SFunction<T, LocalDateTime> deletedAtGetter,
            SFunction<T, Long> deletedByGetter) {
        SoftDeletes.mark(mapper, idGetter, id, isDeletedGetter, deletedAtGetter, deletedByGetter);
    }

    /** 将食品数据库实体转换成管理端页面使用的 DTO。 */
    private AdminFoodDtos.FoodItem toFood(FoodNutrition f, Map<Long, String> catNames) {
        return AdminFoodDtos.FoodItem.builder()
                .id(f.getId())
                .name(f.getFoodName())
                .categoryId(f.getCategoryId())
                .categoryName(
                        f.getCategoryId() == null
                                ? ""
                                : catNames.getOrDefault(f.getCategoryId(), ""))
                .carbs(f.getCarbsPer100g())
                .cal(f.getCaloriesPer100g())
                .gi(f.getGiValue())
                .image(f.getImageUrl() == null ? "" : f.getImageUrl())
                .description("")
                .enabled(f.getShelfStatus() == null || f.getShelfStatus() == 1)
                .updatedAt(fmt(f.getGmtModified()))
                .nutritionSource(f.getNutritionSource() == null ? "MANUAL" : f.getNutritionSource())
                .sourceModel(f.getSourceModel())
                .reviewImage(
                        FoodReviewImageService.hasSourcePhoto(f)
                                ? "/admin/v1/foods/" + f.getId() + "/review-image"
                                : "")
                .build();
    }

    /** 查询分类；不存在时抛出统一的 404 业务异常。 */
    private FoodCategory requireCategory(Long id) {
        FoodCategory row = foodCategoryMapper.selectById(id);
        if (row == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "分类不存在");
        }
        return row;
    }

    /** 查询食品；不存在时抛出统一的 404 业务异常。 */
    private FoodNutrition requireFood(Long id) {
        FoodNutrition row = foodNutritionMapper.selectById(id);
        if (row == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "食物不存在");
        }
        return row;
    }

    /** 将时间转换为管理端需要的字符串；时间为空时返回空字符串。 */
    private static String fmt(LocalDateTime t) {
        return t == null ? "" : t.format(FMT);
    }
}

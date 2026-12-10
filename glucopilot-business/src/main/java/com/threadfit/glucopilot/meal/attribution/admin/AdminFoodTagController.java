package com.threadfit.glucopilot.meal.attribution.admin;

import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.common.constant.PermCodes;
import com.threadfit.glucopilot.meal.attribution.admin.dto.AdminFoodTagDtos;
import com.threadfit.glucopilot.meal.attribution.admin.service.AdminFoodTagService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理后台成分属性标签字典接口。
 *
 * <p>权限复用营养库管理权限 {@code food:library:manage}：能维护食物的运营
 * 才能维护标签字典，不再单开一套权限点。
 */
@RestController
@RequestMapping("/admin/v1")
@RequiredArgsConstructor
public class AdminFoodTagController {

    private final AdminFoodTagService adminFoodTagService;

    /** 标签字典列表；默认只返回启用项，编辑弹窗传 includeDisabled=true 拿全量。 */
    @GetMapping("/food-tags")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.FOOD_LIBRARY_MANAGE + "')")
    public ApiResponse<List<AdminFoodTagDtos.FoodTagItem>> list(
            @RequestParam(required = false, defaultValue = "false") boolean includeDisabled) {
        return ApiResponse.ok(adminFoodTagService.list(includeDisabled));
    }

    /** 新建标签编码（三期）。 */
    @PostMapping("/food-tags")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.FOOD_LIBRARY_MANAGE + "')")
    public ApiResponse<AdminFoodTagDtos.FoodTagItem> create(
            @Valid @RequestBody AdminFoodTagDtos.FoodTagCreateRequest request) {
        return ApiResponse.ok(adminFoodTagService.create(request));
    }

    /** 修改标签名称 / 排序 / 文案 / 启停（二期）。 */
    @PutMapping("/food-tags/{id}")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.FOOD_LIBRARY_MANAGE + "')")
    public ApiResponse<AdminFoodTagDtos.FoodTagItem> update(
            @PathVariable Long id, @Valid @RequestBody AdminFoodTagDtos.FoodTagUpdateRequest request) {
        return ApiResponse.ok(adminFoodTagService.update(id, request));
    }

    /** 删除标签编码（三期）：内置编码与被引用标签会被拒绝。 */
    @DeleteMapping("/food-tags/{id}")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.FOOD_LIBRARY_MANAGE + "')")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        adminFoodTagService.delete(id);
        return ApiResponse.ok();
    }

    /** 标签→适食档位映射（三期）；tier 为空表示停用该标签的判定规则。 */
    @PutMapping("/food-tags/{id}/suitability")
    @PreAuthorize("@ss.hasPermi('" + PermCodes.FOOD_LIBRARY_MANAGE + "')")
    public ApiResponse<AdminFoodTagDtos.FoodTagItem> saveSuitability(
            @PathVariable Long id,
            @RequestBody AdminFoodTagDtos.FoodTagSuitabilityRequest request) {
        return ApiResponse.ok(adminFoodTagService.saveSuitability(id, request));
    }
}

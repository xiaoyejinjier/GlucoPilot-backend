package com.threadfit.glucopilot.meal.attribution.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;

/**
 * 管理端成分属性标签字典的数据传输对象集合（方案 §5/§6）。
 */
public final class AdminFoodTagDtos {

    private AdminFoodTagDtos() {
    }

    /** 标签字典行：含被引用食物数与当前适食档位，管理端一次拿全，不再二次查询。 */
    @Data
    @Builder
    public static class FoodTagItem {
        private Long id;
        /** 标签编码，创建后不可修改。 */
        private String tagCode;
        private String tagName;
        /** CARB_QUALITY / SUGAR / FAT_PROTEIN / FIBER */
        private String tagGroup;
        /** RISK / NEUTRAL / POSITIVE */
        private String direction;
        /** 归因排序，升序优先。 */
        private Integer priority;
        /** 归因文案模板，支持 {foodNames}。 */
        private String copyTpl;
        private Boolean enabled;
        /** 引用该标签的未删除食物数。 */
        private Long foodCount;
        /** 对应 TAG 规则的档位；null 表示未配置（该标签不参与适食判定）。 */
        private String suitabilityTier;
        private String suitabilityAdviceText;
        /** 内置六个编码：禁止删除，只能停用。 */
        private Boolean builtIn;
    }

    /** 二期更新请求：tagCode/tagGroup/direction 只读，只有下列白名单字段生效。 */
    @Data
    public static class FoodTagUpdateRequest {
        /** 只读校验：与库中不一致时直接拒绝，防止前端误传改编码。 */
        private String tagCode;

        @NotBlank
        @Size(max = 32)
        private String tagName;

        @NotNull
        private Integer priority;

        @Size(max = 255)
        private String copyTpl;

        private Boolean enabled;
    }

    /** 三期新建请求：编码创建后不可改，档位可一并配置。 */
    @Data
    public static class FoodTagCreateRequest {
        @NotBlank
        @Size(max = 28)
        private String tagCode;

        @NotBlank
        @Size(max = 32)
        private String tagName;

        @NotBlank
        private String tagGroup;

        @NotBlank
        private String direction;

        @NotNull
        private Integer priority;

        @Size(max = 255)
        private String copyTpl;

        /** LOW / MODERATE / HIGH；RISK 标签启用时必填。 */
        private String suitabilityTier;

        @Size(max = 255)
        private String suitabilityAdviceText;

        /** 是否创建即启用；默认 false，先配好档位再启用。 */
        private Boolean enabled;
    }

    /** 标签→适食档位映射请求；tier 为空表示停用该标签的判定规则。 */
    @Data
    public static class FoodTagSuitabilityRequest {
        /** LOW / MODERATE / HIGH；null 或空串=停用。 */
        private String tier;

        /** 单项建议文案，支持 {foodName}；为空时由引擎按档位兜底。 */
        private String adviceText;
    }
}

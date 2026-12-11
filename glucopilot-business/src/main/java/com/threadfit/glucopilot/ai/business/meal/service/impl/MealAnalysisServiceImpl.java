package com.threadfit.glucopilot.ai.business.meal.service.impl;

import com.threadfit.glucopilot.ai.scene.SceneCode;
import com.threadfit.glucopilot.ai.routing.SceneModelResolver;
import com.threadfit.glucopilot.ai.vision.VisionAnalyzer;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.analysis.MealAnalysisSnapshotStore;
import com.threadfit.glucopilot.common.constant.GlucoseNodes;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.common.enums.CodeEnum.MediaBizType;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.idempotency.IdempotencyStore;
import com.threadfit.glucopilot.common.util.JsonUtils;
import com.threadfit.glucopilot.file.entity.MediaFile;
import com.threadfit.glucopilot.file.service.MediaFileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import com.threadfit.glucopilot.ai.business.meal.dto.MealAnalysisDtos;
import com.threadfit.glucopilot.ai.business.meal.service.MealAnalysisService;
import com.threadfit.glucopilot.ai.business.meal.service.MealFoodCatalogService;
import com.threadfit.glucopilot.meal.attribution.service.FoodTagCatalog;
import com.threadfit.glucopilot.meal.attribution.service.MealTagResolver;
import com.threadfit.glucopilot.meal.composition.CookAdjustRuleService;
import com.threadfit.glucopilot.meal.composition.MealCompositionAssembler;
import com.threadfit.glucopilot.meal.support.IngredientKeyUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class MealAnalysisServiceImpl implements MealAnalysisService {
    private final MediaFileService mediaFiles;
    private final VisionAnalyzer vision;
    private final MealFoodCatalogService catalog;
    private final MealTagResolver tagResolver;
    /** 回显 / 溯源用的模型编码：必须走场景解析，否则记录里写的是 yaml 的模型、实际调的是后台绑定的模型。 */
    private final SceneModelResolver sceneModelResolver;
    private final JsonUtils json;
    private final IdempotencyStore idempotency;
    private final MealAnalysisSnapshotStore snapshots;
    /** 做法调整规则（烹调油/含水提示），只服务展示。 */
    private final CookAdjustRuleService cookAdjustRuleService;
    /** 标签字典只读视图：成分卡里显示中文标签名，新增编码不再显示原始 code。 */
    private final FoodTagCatalog foodTagCatalog;

    private static final SecureRandom TOKEN_RANDOM = new SecureRandom();

    /** 与 {@code MealFoodCatalogServiceImpl} 读同一个配置项：重放旧缓存时按当前阈值重算，不信任缓存里的标记。 */
    @Value("${ai.meal.low-confidence-threshold:70}")
    private int lowConfidenceThreshold = 70;

    /**
     * 取本轮的餐食照片，并把「不是你的/不存在」与「类型不对」分开报。
     *
     * <p>两种情况的修复动作完全不同：前者要用户重新从相册选，后者要用户走「拍餐食」入口重传。
     * 都回一句「餐食照片不存在或不属于当前用户」时，用户只会反复重拍同一张图。
     *
     * @param mediaId 请求里的媒体 id
     * @param userId  当前用户
     * @return 可用的餐食照片
     * @throws BizException 404 不存在/非本人；400 是本人的文件但不是餐食照
     */
    private MediaFile findMealPhoto(Long mediaId, Long userId) {
        MediaFile media = mediaFiles.findOwnedMedia(mediaId, userId, MediaBizType.MEAL);
        if (media != null) {
            return media;
        }
        if (mediaFiles.findOwnedMedia(mediaId, userId) != null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这张图不是餐食照片，请用「拍餐食」入口重新拍摄上传");
        }
        throw new BizException(ErrorCode.NOT_FOUND, "餐食照片不存在或不属于当前用户");
    }
    @Override
    public MealAnalysisDtos.Result analyze(Long userId, MealAnalysisDtos.Request request) {
        if (!GlucoseNodes.isMealNode(request.getNodeCode())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请选择早餐、中餐或晚餐节点");
        }
        MediaFile media = findMealPhoto(request.getMediaId(), userId);
        if (media == null) throw new BizException(ErrorCode.NOT_FOUND, "餐食照片不存在或不属于当前用户");
        String foodText = request.getFoodText() == null ? "" : request.getFoodText().trim();
        String header = RequestContext.getIdempotencyKey();
        String key = header == null ? null : IdempotencyStore.key(
                "meal:analysis:" + request.getMediaId() + ":" + hash(foodText), userId, header);
        if (key != null) {
            IdempotencyStore.Claim claim = idempotency.claim(key);
            if (claim instanceof IdempotencyStore.Claim.Replay replay) {
                MealAnalysisDtos.Result cached = json.fromJson(replay.json(), MealAnalysisDtos.Result.class);
                // 旧缓存不含 needsConfirmation（或为 null），重放时无条件按明细重算，避免旧标记被固化。
                cached.setNeedsConfirmation(needsConfirmation(cached.getItems()));
                // 旧缓存也没有 composition：用缓存里的明细按当前规则重算，保证新旧缓存行为一致。
                cached.setComposition(
                        MealCompositionAssembler.assemble(
                                toCompositionRows(cached.getItems()),
                                cookAdjustRuleService.load(),
                                foodTagCatalog.names()));
                return cached;
            }
            if (claim instanceof IdempotencyStore.Claim.InFlight) {
                throw new BizException(ErrorCode.CONFLICT, "相同请求处理中，请稍后重试");
            }
        }
        try {
            // 回显/溯源用的模型编码取自场景解析（场景绑定 → 视觉默认 → yaml 通道兜底），
            // 与下面 vision.analyze(...) 真正走的模型同源；读 yaml 的 ai.meal.model 会写错。
            String model = sceneModelResolver.modelCode(SceneCode.MEAL_ANALYSIS);
            String raw;
            try {
                raw = vision.analyze(media, SceneCode.MEAL_ANALYSIS,
                        "识别图片中的餐食并输出约定 JSON。补充文字仅是识别线索：" + foodText);
            } catch (BizException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new BizException(ErrorCode.INTERNAL_ERROR, "餐食识别调用失败，请检查千问视觉模型及 API 配置后重试");
            }
            MealAnalysisDtos.ModelResult recognized = parse(raw);
            List<MealAnalysisDtos.Item> items = new ArrayList<>();
            LinkedHashSet<String> warnings = new LinkedHashSet<>();
            // 去重键 = 食物名 + 菜品名：同一道菜内同食材只留一条，不同菜品用到同一食材要分别保留
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            if (recognized.getWarning() != null && !recognized.getWarning().isBlank()) {
                warnings.add(recognized.getWarning().substring(0, Math.min(200, recognized.getWarning().length())));
            }
            int newCount = 0;
            LinkedHashSet<String> missingNutrition = new LinkedHashSet<>();
            for (MealAnalysisDtos.ModelFood food : recognized.getFoods()) {
                if (food == null) continue;
                String name = MealFoodCatalogService.normalizeName(food.getName());
                String dish = MealFoodCatalogService.normalizeDishName(food.getDishName());
                String dedupeKey = name + '\u0000' + (dish == null ? "" : dish);
                if (name.isBlank() || name.length() > 64 || !seen.add(dedupeKey)) continue;
                MealFoodCatalogService.Resolution resolution = catalog.resolve(food, model, media.getId());
                items.add(resolution.item());
                if (resolution.added()) newCount++;
                // 克重可选：缺失只提示可补充，不阻塞保存
                if (resolution.item().getWeightG() == null) warnings.add("未识别到重量，可手动补充");
                if (resolution.item().getCarbsG() == null) missingNutrition.add(resolution.item().getFoodName());
                if ("AI_ESTIMATE".equals(resolution.item().getNutritionSource())) warnings.add("新食品营养为模型估算，已加入食品库待运营核对");
            }
            if (items.isEmpty()) throw new BizException(ErrorCode.BIZ_REJECTED, "未识别出餐食，请重新拍摄清晰照片");
            tagResolver.enrichAnalysisTags(items);
            if (!missingNutrition.isEmpty()) warnings.add(missingNutritionWarning(List.copyOf(missingNutrition)));
            var result = MealAnalysisDtos.Result.builder().model(model).items(items)
                    .carbsG(total(items, false)).caloriesKcal(total(items, true))
                    .matchedCount((int) items.stream().filter(item -> "LIBRARY".equals(item.getNutritionSource())).count())
                    .newFoodsCount(newCount).warnings(List.copyOf(warnings))
                    .composition(
                            MealCompositionAssembler.assemble(
                                    toCompositionRows(items), cookAdjustRuleService.load(),
                                    foodTagCatalog.names()))
                    .needsConfirmation(needsConfirmation(items)).build();
            issueAnalysisToken(userId, request.getMediaId(), request.getNodeCode(), model, items, result);
            if (key != null) idempotency.complete(key, result);
            return result;
        } catch (RuntimeException ex) {
            if (key != null) idempotency.release(key);
            throw ex;
        }
    }

    /**
     * 生成识别快照令牌并写入 Redis（3b1 只写不读，保存链路自 3b2 起才消费）。
     * <p>快照写入失败<b>不得影响识别结果</b>：令牌置空，前端按「无令牌」处理；识别是主功能，token 是增强项。
     * 幂等重放走缓存分支，不重建快照，因此这里只在真正跑完识别的路径上调用。
     */
    private void issueAnalysisToken(Long userId, Long mediaId, String nodeCode, String model,
                                    List<MealAnalysisDtos.Item> items, MealAnalysisDtos.Result result) {
        String token = newToken();
        MealAnalysisSnapshotStore.Snapshot snapshot = new MealAnalysisSnapshotStore.Snapshot(
                userId, mediaId, nodeCode, System.currentTimeMillis(), model, toSnapshotItems(items));
        if (!snapshots.put(userId, token, snapshot)) {
            log.warn("餐食识别快照不可用，本次返回空 analysisToken：userId={} mediaId={}", userId, mediaId);
            return;
        }
        result.setAnalysisToken(token);
    }

    private static List<MealAnalysisSnapshotStore.SnapshotItem> toSnapshotItems(List<MealAnalysisDtos.Item> items) {
        List<MealAnalysisSnapshotStore.SnapshotItem> list = new ArrayList<>(items.size());
        for (MealAnalysisDtos.Item item : items) {
            list.add(new MealAnalysisSnapshotStore.SnapshotItem(
                    item.getFoodName(), item.getDishName(), item.getRole(), item.getCookMethod(),
                    item.getFoodId(), item.getLibraryFoodId(), item.getCategoryCode(),
                    item.getGiValue(), item.getNutritionSource(), item.getLibraryStatus(), item.getConfidence()));
        }
        return list;
    }

    /** 32 字节随机 + Base64URL 无填充（43 字符）；不用 UUID，避免熵不足且无扩展空间。 */
    private static String newToken() {
        byte[] bytes = new byte[32];
        TOKEN_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * 识别明细 → 两层结构输入。
     *
     * <p>ingredientKey 复用 {@link IngredientKeyUtils}，保证与保存后的
     * {@code meal_food_item.ingredient_key} 一致；AI 估算行返回 null，由组装器退化为名称+分类。</p>
     */
    static List<MealCompositionAssembler.ItemRow> toCompositionRows(List<MealAnalysisDtos.Item> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<MealCompositionAssembler.ItemRow> rows = new ArrayList<>(items.size());
        for (int index = 0; index < items.size(); index++) {
            MealAnalysisDtos.Item item = items.get(index);
            Long libraryFoodId = parseId(item.getLibraryFoodId());
            String ingredientKey = IngredientKeyUtils.of(
                    libraryFoodId, item.getFoodName(), item.getCategoryCode(), item.getNutritionSource());
            rows.add(new MealCompositionAssembler.ItemRow(
                    item.getFoodName(),
                    item.getDishName(),
                    item.getRole(),
                    item.getCookMethod(),
                    item.getWeightG(),
                    item.getCarbsG(),
                    item.getCaloriesKcal(),
                    item.getCarbsPer100g(),
                    item.getCaloriesPer100g(),
                    item.getGiValue(),
                    ingredientKey,
                    libraryFoodId,
                    item.getCategoryCode(),
                    item.getNutritionSource(),
                    item.getLibraryStatus(),
                    item.getTagCodes(),
                    index));
        }
        return rows;
    }

    private static Long parseId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    MealAnalysisDtos.ModelResult parse(String raw) {
        if (raw == null || raw.length() > 50000) throw new BizException(ErrorCode.BIZ_REJECTED, "餐食识别结果无效，请重试");
        String text = raw.trim().replaceFirst("(?s)^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "").trim();
        MealAnalysisDtos.ModelResult result;
        try {
            result = json.fromJson(text, MealAnalysisDtos.ModelResult.class);
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "模型没有返回有效的食物列表，请重试");
        }
        if (result == null || !Integer.valueOf(1).equals(result.getSchemaVersion())
                || result.getFoods() == null || result.getFoods().size() > 24) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "餐食识别结果格式不正确，请重试");
        }
        return result;
    }

    /**
     * 按当前阈值重算每条明细的标记，并汇总整餐结论。
     * <p>
     * 明细为空或 null 时恒为 true：空结果最需要用户介入，不能因为 {@code anyMatch} 在空集合上返回 false
     * 而被判定为"无需确认"。注意成功路径上 items 为空会先抛 BizException，这里的空判定是防御性的，
     * 主要服务于幂等重放（旧缓存可能是空 items）。
     */
    boolean needsConfirmation(List<MealAnalysisDtos.Item> items) {
        if (items == null || items.isEmpty()) {
            return true;
        }
        boolean any = false;
        for (MealAnalysisDtos.Item item : items) {
            int confidence = item.getConfidence() == null ? 0 : item.getConfidence();
            boolean flag = MealFoodCatalogService.needsConfirmation(confidence, item.getLibraryStatus(), lowConfidenceThreshold);
            item.setNeedsConfirmation(flag);
            any = any || flag;
        }
        return any;
    }

    /**
     * 整餐合计：<b>只累加有值的明细</b>，缺营养的项跳过（食材级拆分后一餐十几样，
     * 只要有一项查不到营养就整餐为 null，用户看到的是「这顿饭算不出来」）。
     * <p>
     * 跳过不等于假装没吃：缺了哪几样由 {@link #missingNutritionWarning(List)} 写进 warnings，
     * 提示里点名，用户既知道合计偏小、也知道该补哪一项。
     */
    BigDecimal total(List<MealAnalysisDtos.Item> items, boolean calories) {
        BigDecimal total = null;
        for (var item : items) {
            BigDecimal value = calories ? item.getCaloriesKcal() : item.getCarbsG();
            if (value == null) continue;
            total = total == null ? value : total.add(value);
        }
        return total;
    }

    /**
     * 缺营养明细的提示文案：最多点名 3 样，其余折成「等 N 种食材」，并说明合计口径。
     * <p>
     * 限 3 是为了一行读完（前端 warnings 单行展示），而「共 N 种」保留完整信息，
     * 避免用户以为只漏了一样。
     */
    static String missingNutritionWarning(List<String> names) {
        int shown = Math.min(3, names.size());
        String listed = String.join("、", names.subList(0, shown));
        String rest = names.size() > shown ? "等 " + names.size() + " 种食材" : "";
        return listed + rest + " 缺少营养数据，整餐合计未计入（可补充后重新识别）";
    }

    private String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}

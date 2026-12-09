package com.threadfit.glucopilot.ai.business.speech.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.speech.entity.TtsAudioAsset;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 语音播报资产的读写。 */
@Mapper
public interface TtsAudioAssetMapper extends BaseMapper<TtsAudioAsset> {

    /** 按业务键取有效行（不含墓碑）；用于缓存命中判断与"生成中"轮询。 */
    @Select("SELECT * FROM tts_audio_asset WHERE asset_key = #{assetKey} AND is_deleted = 0 LIMIT 1")
    TtsAudioAsset selectByKey(@Param("assetKey") String assetKey);

    /** 命中计数 +1；只更新计数列，避免整行回写把并发状态覆盖掉。 */
    @Update("UPDATE tts_audio_asset SET hit_count = hit_count + 1, last_hit_at = CURRENT_TIMESTAMP(3)"
            + " WHERE asset_key = #{assetKey} AND is_deleted = 0")
    int touchHit(@Param("assetKey") String assetKey);

    /** 生成成功：写入对象存储键并置为就绪。 */
    @Update("UPDATE tts_audio_asset SET storage_key = #{storageKey}, status = 1, updated_by = #{userId},"
            + " gmt_modified = CURRENT_TIMESTAMP(3)"
            + " WHERE asset_key = #{assetKey} AND is_deleted = 0")
    int markReady(@Param("assetKey") String assetKey,
                  @Param("storageKey") String storageKey,
                  @Param("userId") long userId);

    /** 生成失败：置失败态并清空对象键，下次请求可重新占位。 */
    @Update("UPDATE tts_audio_asset SET status = 2, storage_key = '', updated_by = #{userId},"
            + " gmt_modified = CURRENT_TIMESTAMP(3)"
            + " WHERE asset_key = #{assetKey} AND is_deleted = 0")
    int markFailed(@Param("assetKey") String assetKey, @Param("userId") long userId);

    /** 失败行重新占位（从 2 回到 0）；返回 1 表示抢到。 */
    @Update("UPDATE tts_audio_asset SET status = 0, hit_count = 0, updated_by = #{userId},"
            + " gmt_modified = CURRENT_TIMESTAMP(3)"
            + " WHERE asset_key = #{assetKey} AND status = 2 AND is_deleted = 0")
    int reclaimFailed(@Param("assetKey") String assetKey, @Param("userId") long userId);

    /** 过期清理的候选行：先取出来按 storage_key 删对象，再逐行逻辑删除。 */
    @Select("SELECT * FROM tts_audio_asset WHERE status = 1 AND is_deleted = 0"
            + " AND gmt_create < #{cutoff} ORDER BY id LIMIT #{limit}")
    java.util.List<TtsAudioAsset> selectExpired(@Param("cutoff") java.time.LocalDateTime cutoff,
                                                @Param("limit") int limit);

    /** 逻辑删除一行并清空对象键（对象已由调用方删除）。 */
    @Update("UPDATE tts_audio_asset SET is_deleted = 1, deleted_at = CURRENT_TIMESTAMP(3), storage_key = ''"
            + " WHERE id = #{id} AND is_deleted = 0")
    int markExpired(@Param("id") long id);
}

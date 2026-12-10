package com.threadfit.glucopilot.ai.business.speech.job;

import com.threadfit.glucopilot.ai.business.speech.service.SpeechSynthesisService;
import com.threadfit.glucopilot.ai.support.lock.AiConcurrencyPolicy;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 语音播报资产的保留期清理。
 *
 * <h2>为什么需要</h2>
 * 每次播报都会在对象存储里留一个 mp3（一条 600 字回答约 200~400KB）。它们是可重建的派生资源，
 * 留着只有两个结果：存储账单变大、清理清单变长。保留 30 天足够覆盖"同一批用户反复听同一段回答"，
 * 更老的音频重建也只要一次合成。
 *
 * <h2>为什么每小时跑一次而不是每天一次</h2>
 * 单次最多清 200 条，跑得勤一点就不需要长时间持锁；遇到积压也只会在几个小时内追平。
 * 用 {@link AiConcurrencyPolicy#markJob(String)} 做多实例独占：N 台机器同时删同一批虽然无害，
 * 但会把日志里的条数打散，看不出真实清理进度。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SpeechAssetCleanupJob {

    /** 单次清理上限：控制单轮耗时，避免长事务与长 GC。 */
    private static final int BATCH = 200;

    /** 任务独占键。 */
    private static final String JOB_KEY = "ai:job:speech-asset-cleanup";

    private final SpeechSynthesisService speechSynthesisService;
    private final AiConcurrencyPolicy concurrencyPolicy;

    /** 每小时第 20 分钟执行（避开凌晨的账单清理与日终统计）。 */
    @Scheduled(cron = "0 20 * * * *")
    public void purgeExpiredAudio() {
        if (!concurrencyPolicy.markJob(JOB_KEY)) {
            return;
        }
        int purged = speechSynthesisService.purgeExpired(BATCH);
        if (purged > 0) {
            log.info("语音播报资产清理完成，本轮 {} 条", purged);
        }
    }
}

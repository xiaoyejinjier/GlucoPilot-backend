package com.threadfit.glucopilot.ai.business.kb.index.dto;

import com.threadfit.glucopilot.ai.business.kb.index.support.KbIndexFailure;
import com.threadfit.glucopilot.common.mq.job.JobOutcome;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 「结果 → ack/nack」的映射是消息层唯一的判断点，所以它值得单独钉住。
 *
 * <p>最容易写错的是 CANCELLED：它是<b>成功</b>的 ack。把它当成失败去重投，会让下架的文档
 * 在死信里转三圈，最后以"重试超限"的名义污染失败率报表。</p>
 */
class KbIndexResultTest {

    @Test
    void successAcks() {
        assertEquals(JobOutcome.SUCCESS,
                KbIndexResult.success(1L, 2L, 3, 10, 10, 88L).outcome());
    }

    @Test
    void cancelledAcksBecauseRetryingWouldOnlyCancelAgain() {
        assertEquals(JobOutcome.SUCCESS,
                KbIndexResult.cancelled(1L, 2L, 3, "版本已下架", 12L).outcome());
    }

    @Test
    void skippedAndNotFoundAckSoTheMessageLeavesTheQueue() {
        assertEquals(JobOutcome.SUCCESS, KbIndexResult.skipped(1L, 2L, 3, "已被领取").outcome());
        assertEquals(JobOutcome.SUCCESS, KbIndexResult.notFound(1L).outcome());
    }

    @Test
    void failedFollowsTheRetryabilityOfTheFailureKind() {
        assertEquals(JobOutcome.RETRYABLE,
                KbIndexResult.failed(1L, 2L, 3, KbIndexFailure.PG_DOWN, "连接被拒", 5L).outcome());
        assertEquals(JobOutcome.PERMANENT,
                KbIndexResult.failed(1L, 2L, 3, KbIndexFailure.PARSE_UNSUPPORTED, "不支持 .doc", 5L).outcome());
    }
}

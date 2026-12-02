package com.threadfit.glucopilot.ai.business.kb.index.support;

import com.threadfit.glucopilot.ai.business.kb.parse.ParseFailureCode;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 失败分类的两条性质：**取值稳定**（进数据库、进报表）与**可重试性判断正确**。
 *
 * <p>为什么值得单独测：这两个东西错了不会报错，只会在半年后表现为"失败率异常高"
 * （把不可重试的格式问题算成可重试，重投 3 次后照样失败）或"某项失败永远查不到"
 * （解析层的枚举漏映射，全部落到 UNKNOWN）。</p>
 */
class KbIndexFailureTest {

    @Test
    void everyParseFailureCodeMapsToAParsePrefixedCode() {
        for (ParseFailureCode code : ParseFailureCode.values()) {
            KbIndexFailure mapped = KbIndexFailure.fromParse(code);
            assertTrue(mapped.code().startsWith("PARSE_"),
                    code + " 应映射到 PARSE_ 前缀，实际 " + mapped.code());
        }
    }

    @Test
    void retryabilityFollowsTheKindOfFailure() {
        // 再试一次可能成功：超时、内部错误、PG 抖动
        assertTrue(KbIndexFailure.PARSE_TIMEOUT.retryable());
        assertTrue(KbIndexFailure.PARSE_INTERNAL.retryable());
        assertTrue(KbIndexFailure.PG_DOWN.retryable());
        assertTrue(KbIndexFailure.PG_WRITE_FAILED.retryable());
        assertTrue(KbIndexFailure.INTERNAL.retryable());
        // 再试也没用：格式、损坏、空文档、缺原文、版本已变
        assertFalse(KbIndexFailure.PARSE_UNSUPPORTED.retryable());
        assertFalse(KbIndexFailure.PARSE_TOO_LARGE.retryable());
        assertFalse(KbIndexFailure.PARSE_CORRUPT.retryable());
        assertFalse(KbIndexFailure.PARSE_EMPTY.retryable());
        assertFalse(KbIndexFailure.PARSE_NEEDS_OCR.retryable());
        assertFalse(KbIndexFailure.CHUNK_EMPTY.retryable());
        assertFalse(KbIndexFailure.STORAGE_MISSING.retryable());
        assertFalse(KbIndexFailure.STATE_CHANGED.retryable());
    }

    @Test
    void scanOnlyDocumentsAreNotCountedAsRetryableFailures() {
        KbIndexFailure failure = KbIndexFailure.fromParse(ParseFailureCode.NEEDS_OCR);
        assertEquals("PARSE_NEEDS_OCR", failure.code());
        assertFalse(failure.retryable(), "扫描件要人补 OCR，重投只是白花钱");
    }

    @Test
    void codesAreUniqueAndScreamingSnake() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (KbIndexFailure failure : KbIndexFailure.values()) {
            assertTrue(seen.add(failure.code()), "error_code 重复：" + failure.code());
            assertEquals(failure.code(), failure.code().toUpperCase(java.util.Locale.ROOT));
        }
    }
}

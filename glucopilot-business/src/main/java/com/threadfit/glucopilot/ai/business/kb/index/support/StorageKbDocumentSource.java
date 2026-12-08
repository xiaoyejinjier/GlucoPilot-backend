package com.threadfit.glucopilot.ai.business.kb.index.support;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDocVersion;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserRegistry;
import com.threadfit.glucopilot.file.storage.ObjectStorageService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * 从对象存储读原文（{@code kb_doc_version.storage_key}）。
 *
 * <h2>为什么先 {@code objectSize} 再 {@code getObject}</h2>
 * {@code getObject} 会把整个对象读进堆；30MB 的 PDF 在并发 2 的消费者上就是 60MB 常驻，
 * 而"文件太大"是用户可修的问题（压缩/拆分），不该靠 OOM 去发现。先 HEAD 一次很便宜。
 *
 * <h2>MANUAL / URL 类型为什么直接失败</h2>
 * 这两类没有原文对象（正文直接写在数据库里，或由抓取器写入）。管道只认"有原文可解析"的版本；
 * 把这些情况当成 {@code STORAGE_MISSING}（不可重试）而不是空指针，后台才能显示一句人话。
 */
@Component
@RequiredArgsConstructor
    /**
     * <p>从对象存储读原文：先取大小做上限校验，再取字节。</p>
     * <p>先问大小再取内容，是为了在 30MB 上限之外拦住"声明很小、实际很大"的文件——
     * 一次性把大文件读进堆里对生产是致命的。</p>
     */
public class StorageKbDocumentSource implements KbDocumentSource {

    private static final Logger LOG = LoggerFactory.getLogger(StorageKbDocumentSource.class);

    private final ObjectStorageService objectStorageService;

    @Override
    /**
     * {@inheritDoc}
     * @param version 版本号（按方法说明是内容版本还是索引代号）
     */
    public byte[] load(KbDocVersion version) {
        String key = version.getStorageKey();
        if (key == null || key.isBlank()) {
            throw new KbIndexException(KbIndexFailure.STORAGE_MISSING,
                    "版本没有原文对象（sourceType=" + version.getSourceType() + "），无法解析");
        }
        long size = objectStorageService.objectSize(key);
        if (size > ParserRegistry.MAX_BYTES) {
            throw new KbIndexException(KbIndexFailure.PARSE_TOO_LARGE,
                    "原文 " + size + " 字节，超过解析上限 " + ParserRegistry.MAX_BYTES);
        }
        byte[] bytes = objectStorageService.getObject(key);
        if (bytes == null || bytes.length == 0) {
            throw new KbIndexException(KbIndexFailure.STORAGE_MISSING, "原文对象为空：" + key);
        }
        LOG.debug("知识库原文已读取 storageKey={} bytes={}", key, bytes.length);
        return bytes;
    }
}

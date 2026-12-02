package com.threadfit.glucopilot.ai.business.kb.index.support;

import com.threadfit.glucopilot.ai.business.kb.index.entity.KbDocVersion;

/**
 * 原文读取口：把「版本行」变成「要解析的字节」。
 *
 * <h2>为什么单独抽一层</h2>
 * 管道不该知道原文存在 MinIO 还是本地磁盘，也不该知道 key 怎么拼——那是
 * {@code ObjectStorageService} 的事。抽出来的第二个好处是测试：管道单测用内存实现返回
 * 一段固定的 Markdown，既不连 MinIO 也不造二进制文件。
 *
 * <h2>为什么读字节而不是流</h2>
 * 解析层要多次读同一份内容（判 magic、判编码、再解析），{@code InputStream} 不能重放；
 * 30MB 上限已经把内存代价钉住了。
 */
public interface KbDocumentSource {

    /**
     * 读取某版本的原文。
     *
     * @throws KbIndexException {@code STORAGE_MISSING}（没有 storageKey / 对象不存在）、
     *                          {@code PARSE_TOO_LARGE}（超过解析上限）
     */
    byte[] load(KbDocVersion version);
}

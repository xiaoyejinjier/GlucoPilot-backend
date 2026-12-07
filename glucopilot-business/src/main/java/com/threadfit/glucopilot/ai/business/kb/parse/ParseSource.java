package com.threadfit.glucopilot.ai.business.kb.parse;

import java.util.Locale;

/**
 * 待解析的原始文档。
 *
 * <p>刻意传 {@code byte[]} 而不是 {@code InputStream}：解析器要多次读同一份数据
 * （判 magic、判编码、再真正解析），流只能读一次；而 30MB 的字节数组在上传场景里本来就在内存中，
 * 再包一层流只是多一次对象分配。</p>
 *
 * @param bytes     文件内容（不可变约定：解析器不得修改）
 * @param fileName  原始文件名，用于取扩展名；可为 {@code null}
 * @param mediaType 浏览器/客户端上报的 media type；可为 {@code null}
 */
public record ParseSource(byte[] bytes, String fileName, String mediaType) {

    public ParseSource {
        if (bytes == null) {
            throw new IllegalArgumentException("文档内容不能为空");
        }
    }

    /**
     * 原始字节数，用于体积上限校验。
     */
    public long sizeBytes() {
        return bytes.length;
    }

    /** 文件名里的小写扩展名（不含点）；无文件名或无扩展名返回 {@code null}。 */
    public String extension() {
        if (fileName == null || fileName.isBlank()) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}

package com.threadfit.glucopilot.ai.business.kb.parse.support;

import com.threadfit.glucopilot.ai.business.kb.parse.ParseFailureCode;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserException;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.ArrayList;
import java.util.List;

/**
 * 文本类文档的解码器（txt / md 共用）。
 *
 * <h2>为什么必须严格解码再回退</h2>
 * {@code new String(bytes)} 遇到非法字节会静默塞 U+FFFD（�）：医疗文档里被替换掉的
 * 可能正是「2mg」的「2」，而且没人会发现——直到用户问到剂量。
 * 所以先按 {@link CodingErrorAction#REPORT} 严格试 UTF-8，失败再试 GBK，
 * 仍失败就明确报 {@code ENCODING_UNDETECTABLE}，而不是把乱码喂给切片与 embedding。
 */
public final class TextDecoder {

    private TextDecoder() {
    }

    /** 解码结果。 */
    public record Decoded(String text, Charset charset, List<ParseWarning> warnings) {
    }

    /**
     * 把字节解成文本：先按 UTF-8 严格解码，失败再按 GBK，都不行则报不可识别。
     * <p>为什么"严格"解码：默认解码器遇到坏字节会替换成问号而不报错，
     * 结果是整篇文档悄悄变成乱码——宁可失败，也不要产出看似正常的内容。</p>
     * @param bytes 原始字节
     * @return 文本、实际使用的字符集与必要时的警告
     * @param bytes 文件内容（一次性读入内存，调用方需先校验体积上限）
     */
    public static Decoded decode(byte[] bytes) {
        byte[] body = stripBom(bytes);
        List<ParseWarning> warnings = new ArrayList<>(1);
        try {
            return new Decoded(decodeStrict(body, StandardCharsets.UTF_8), StandardCharsets.UTF_8, warnings);
        } catch (CharacterCodingException utf8Failed) {
            try {
                Charset gbk = Charset.forName("GBK");
                String text = decodeStrict(body, gbk);
                warnings.add(ParseWarning.of(ParseWarning.Code.ENCODING_FALLBACK,
                        "文件不是 UTF-8，已按 GBK 解析；若出现乱码请另存为 UTF-8 后重新上传"));
                return new Decoded(text, gbk, warnings);
            } catch (CharacterCodingException | UnsupportedCharsetException gbkFailed) {
                throw new ParserException(ParseFailureCode.ENCODING_UNDETECTABLE,
                        "无法识别文件编码（既不是 UTF-8 也不是 GBK），请另存为 UTF-8 后重试");
            }
        }
    }

    private static String decodeStrict(byte[] bytes, Charset charset) throws CharacterCodingException {
        return charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }

    private static byte[] stripBom(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            byte[] body = new byte[bytes.length - 3];
            System.arraycopy(bytes, 3, body, 0, body.length);
            return body;
        }
        return bytes;
    }
}

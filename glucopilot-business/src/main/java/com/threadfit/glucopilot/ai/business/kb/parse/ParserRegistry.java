package com.threadfit.glucopilot.ai.business.kb.parse;

import com.threadfit.glucopilot.ai.business.kb.parse.support.HeadingHeuristics;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 解析器注册表 + 格式判定。所有解析入口都必须经过它。
 *
 * <h2>为什么判定顺序是「magic → 扩展名 → media type」</h2>
 * 三个来源的可信度依次下降：文件头是内容自己说的，扩展名是文件名说的，media type 是客户端说的。
 * 三者不一致时以 magic 为准并记 {@code CONTENT_TYPE_MISMATCH} 警告——
 * 这条警告很有用：它往往说明用户把 docx 改名成了 pdf，或者上传组件传错了类型。
 *
 * <h2>为什么不在这里做"安全扫描"</h2>
 * 我们只拒绝对明确不支持的格式与超过上限的体积；
 * PDF 里的 JS、docx 里的宏都不执行（pdfbox/poi 只读结构），所以不需要额外的沙箱判断。
 */
@Component
    /**
     * <p>解析器注册表与入口：判定格式、校验体积、分发给具体解析器。</p>
     * <p>格式判定顺序是 magic → 扩展名 → media type：magic 最可信（改了后缀的文件也能认出来），
     * 扩展名兜底，media type 只在前两者都无解时参考。{@code .doc}（OLE2）与 HTML 明确不支持，
     * 给出可懂的失败码而不是让解析器吐出半截内容。</p>
     */
public class ParserRegistry {

    /** 单文件大小上限：30MB。超过这个量的说明书/指南已经不属于"文档"，而属于扫描件归档。 */
    public static final long MAX_BYTES = 30L * 1024 * 1024;

    /** 支持的最深层级；更深的压到 3，避免切片面包屑变成「A > B > C > D > E」。 */
    public static final int MAX_HEADING_LEVEL = 3;

    /** PDF 文件头。 */
    private static final byte[] MAGIC_PDF = {'%', 'P', 'D', 'F', '-'};

    /** ZIP 容器头（docx 是 zip）。 */
    private static final byte[] MAGIC_ZIP = {'P', 'K', 0x03, 0x04};

    /** OLE2 复合文档（.doc/.xls/.ppt）——明确不支持。 */
    private static final byte[] MAGIC_OLE2 = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0};

    private final Map<DocumentFormat, DocumentParser> parsers = new EnumMap<>(DocumentFormat.class);

    /**
     * 构造注册表。<b>启动期就校验</b>：同一格式注册两次直接抛异常，避免运行到一半才发现。
     * @param discovered 容器里的全部解析器实现
     * @param discovered 探测到的格式（扩展名与 magic 冲突时以 magic 为准）
     */
    public ParserRegistry(List<DocumentParser> discovered) {
        List<DocumentParser> list = discovered == null ? List.of() : discovered;
        for (DocumentParser parser : list) {
            DocumentParser previous = parsers.put(parser.format(), parser);
            if (previous != null) {
                // 启动即失败：两个解析器抢同一格式，运行时只会有一个生效，另一个永远静默
                throw new IllegalStateException("文档格式 " + parser.format() + " 注册了多个解析器："
                        + previous.getClass().getName() + " 与 " + parser.getClass().getName());
            }
        }
    }

    /** 已注册的格式（管理端「支持哪些格式」用它，别硬编码）。 */
    public List<DocumentFormat> supportedFormats() {
        return new ArrayList<>(parsers.keySet());
    }

    /**
     * 某个格式是否有解析器。
     * @param format 格式
     * @return 已注册时为 true
     * @param format 文档格式（PDF / DOCX / MARKDOWN / TXT）
     */
    public boolean supports(DocumentFormat format) {
        return parsers.containsKey(format);
    }

    /**
     * 判定格式（不解析）。判不出来时抛 {@link ParserException}（{@code UNSUPPORTED_FORMAT}）。
     * @param source 数据来源（`kb_doc_version.source_type`：UPLOAD / MANUAL / URL）
     */
    public DocumentFormat detect(ParseSource source) {
        Optional<DocumentFormat> byMagic = detectByMagic(source.bytes());
        Optional<DocumentFormat> byExtension = DocumentFormat.byExtension(source.extension());
        Optional<DocumentFormat> byMediaType = DocumentFormat.byMediaType(source.mediaType());

        if (byMagic.isPresent()) {
            return byMagic.get();
        }
        if (byExtension.isPresent()) {
            return byExtension.get();
        }
        if (byMediaType.isPresent()) {
            return byMediaType.get();
        }
        throw new ParserException(ParseFailureCode.UNSUPPORTED_FORMAT,
                "不支持的文档格式，仅支持 " + String.join(" / ", DocumentFormat.allExtensions()));
    }

    /**
     * 解析入口：校验大小 → 判定格式 → 交给对应解析器。
     * @param source 数据来源（`kb_doc_version.source_type`：UPLOAD / MANUAL / URL）
     */
    public ParsedDocument parse(ParseSource source) {
        if (source == null) {
            throw new ParserException(ParseFailureCode.EMPTY_DOCUMENT, "文档内容为空");
        }
        if (source.bytes().length == 0) {
            throw new ParserException(ParseFailureCode.EMPTY_DOCUMENT, "文档内容为空");
        }
        if (source.sizeBytes() > MAX_BYTES) {
            throw new ParserException(ParseFailureCode.TOO_LARGE,
                    "文档超过 " + (MAX_BYTES / 1024 / 1024) + "MB 上限，请拆分后再上传");
        }
        rejectOle2(source);
        DocumentFormat format = detect(source);
        DocumentParser parser = parsers.get(format);
        if (parser == null) {
            throw new ParserException(ParseFailureCode.UNSUPPORTED_FORMAT, "暂不支持解析 " + format + " 文档");
        }
        ParsedDocument parsed = parser.parse(source);
        return withMediaTypeWarning(source, parsed);
    }

    /** 上报的 media type 与实际判定不一致时补一条警告（只提示，不影响解析）。 */
    private ParsedDocument withMediaTypeWarning(ParseSource source, ParsedDocument parsed) {
        Optional<DocumentFormat> byMediaType = DocumentFormat.byMediaType(source.mediaType());
        if (byMediaType.isPresent() && byMediaType.get() == parsed.format()) {
            return parsed;
        }
        if (byMediaType.isEmpty() && (source.mediaType() == null || source.mediaType().isBlank())) {
            return parsed;
        }
        List<ParseWarning> warnings = new ArrayList<>(parsed.warnings());
        warnings.add(ParseWarning.of(ParseWarning.Code.CONTENT_TYPE_MISMATCH,
                "上报的类型为 " + source.mediaType() + "，实际按 " + parsed.format() + " 解析"));
        return new ParsedDocument(parsed.title(), parsed.format(), parsed.blocks(), parsed.stats(), warnings);
    }

    /** {@code .doc} 之类明确不支持的容器：给出可执行的提示，而不是让它走进 docx 解析器报"文件损坏"。 */
    private void rejectOle2(ParseSource source) {
        if (startsWith(source.bytes(), MAGIC_OLE2)) {
            throw new ParserException(ParseFailureCode.UNSUPPORTED_FORMAT,
                    "不支持 .doc/.xls 等旧版 Office 格式，请另存为 docx 或 pdf 后上传");
        }
    }

    private Optional<DocumentFormat> detectByMagic(byte[] bytes) {
        if (startsWith(bytes, MAGIC_PDF)) {
            return Optional.of(DocumentFormat.PDF);
        }
        if (startsWith(bytes, MAGIC_ZIP)) {
            // 只认 zip 容器为 docx；xlsx/pptx 会在 DOCX 解析器里报"缺少 word/document.xml"
            return Optional.of(DocumentFormat.DOCX);
        }
        if (looksLikeHtml(bytes)) {
            throw new ParserException(ParseFailureCode.UNSUPPORTED_FORMAT,
                    "不支持 HTML 文档，请另存为 pdf 或 docx 后上传");
        }
        return Optional.empty();
    }

    private boolean looksLikeHtml(byte[] bytes) {
        int limit = Math.min(bytes.length, 512);
        StringBuilder head = new StringBuilder(limit);
        for (int i = 0; i < limit; i++) {
            head.append((char) (bytes[i] & 0xFF));
        }
        String s = head.toString().toLowerCase(java.util.Locale.ROOT).trim();
        return s.startsWith("<!doctype html") || s.startsWith("<html");
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * 供解析器复用：把层级夹到 {@link #MAX_HEADING_LEVEL}。
     * @param level 标题层级（1~3）；块编辑里 0 表示降级为正文
     */
    public static int clampLevel(int level) {
        if (level < 1) {
            return 1;
        }
        return Math.min(level, MAX_HEADING_LEVEL);
    }

    /** 供解析器复用：标题启发式常量转出去，避免各解析器自己写一套阈值。 */
    public static int maxHeadingChars() {
        return HeadingHeuristics.MAX_HEADING_CHARS;
    }
}

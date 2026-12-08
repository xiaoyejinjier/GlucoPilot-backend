package com.threadfit.glucopilot.ai.business.kb.doc.support;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 块序列 ↔ JSON（{@code kb_doc_version.blocks_json}）。
 *
 * <h2>为什么手写编解码，不用 Jackson 多态</h2>
 * {@link Block} 是 sealed interface + 6 个 record，Jackson 多态要么开 {@code @JsonTypeInfo} 注解
 * （把序列化细节写进领域模型），要么注册子类型（每加一种块要改两处）。这里换一个更小的代价：
 * 显式写出每种块的字段，类型名就是 {@code type} 字段。代价是加第 7 种块时要改这个类——
 * 而这恰好是应该被提醒的事（新块类型会影响切片与预览的每个分支）。
 *
 * <h2>为什么不存 {@code ParsedDocument} 整个对象</h2>
 * 只有 {@code blocks} 会被人改；{@code stats}/{@code warnings} 是那次解析的产物，
 * 改块之后它们就不再成立（块数变了）。所以 JSON 里只存块序列，stats 每次预览按块现算。
 */
@Component
    /**
     * <p>{@code Block} 序列与 {@code blocks_json} 之间的编解码。</p>
     * <p>手写 Map 编解码而不是直接序列化 sealed interface：块的六个实现是内部类型，
     * 序列化器会写进 {@code @class} 之类的东西，跨版本升级就炸；手写只依赖 {@code type} 字段，
     * 新增块类型时旧数据仍可读（读到未知 type 跳过而不是抛错）。</p>
     */
public class KbBlockCodec {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final TypeReference<List<Map<String, Object>>> ROW_LIST =
            new TypeReference<List<Map<String, Object>>>() {
            };

    /** 块类型名（对外就是 JSON 里的 {@code type}，也是前端渲染分支的键）。 */
    public static final String TYPE_HEADING = "HEADING";

    public static final String TYPE_PARAGRAPH = "PARAGRAPH";

    public static final String TYPE_TABLE = "TABLE";

    public static final String TYPE_CODE = "CODE";

    public static final String TYPE_IMAGE = "IMAGE";

    public static final String TYPE_PAGE_BREAK = "PAGE_BREAK";

    /**
     * 把块序列编码成 JSON 文本，写入 {@code kb_doc_version.blocks_json}。
     * @param blocks 块序列（解析结果，按文档顺序，不修改入参）
     */
    public String toJson(List<Block> blocks) {
        List<Map<String, Object>> rows = new ArrayList<>(blocks.size());
        for (Block block : blocks) {
            rows.add(toRow(block));
        }
        return MAPPER.writeValueAsString(rows);
    }

    /**
     * 反序列化；{@code json} 为空返回空列表。
     *
     * <p>未知 {@code type} 直接跳过而不是抛错：块格式将来会加类型，旧版本行里的"未来类型"
     * 在读的时候被忽略，比让整篇文档打不开要好。
     * @param json JSON 文本（解析失败按方法说明处理，不回显原文）
     */
    public List<Block> fromJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        /**
         * 块的类型标识，写入 JSON 的 {@code type} 字段，也是解码时的分派依据。
         */
        List<Map<String, Object>> rows = MAPPER.readValue(json, ROW_LIST);
        List<Block> blocks = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Block block = fromRow(row);
            if (block != null) {
                blocks.add(block);
            }
        }
        return blocks;
    }

    /**
     * 单块的类型名（预览里前端按它选渲染分支）。
     * @param block 单个块（类型由 sealed interface 区分）
     */
    public static String typeOf(Block block) {
        if (block instanceof Block.Heading) {
            return TYPE_HEADING;
        }
        if (block instanceof Block.Paragraph) {
            return TYPE_PARAGRAPH;
        }
        if (block instanceof Block.Table) {
            return TYPE_TABLE;
        }
        if (block instanceof Block.Code) {
            return TYPE_CODE;
        }
        if (block instanceof Block.ImageRef) {
            return TYPE_IMAGE;
        }
        return TYPE_PAGE_BREAK;
    }

    private Map<String, Object> toRow(Block block) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("type", typeOf(block));
        switch (block) {
            case Block.Heading h -> {
                row.put("level", h.level());
                row.put("text", h.text());
                row.put("pageNum", h.pageNum());
                row.put("numbered", h.numbered());
            }
            case Block.Paragraph p -> {
                row.put("text", p.text());
                row.put("pageNum", p.pageNum());
                row.put("indent", p.indent());
            }
            case Block.Table t -> {
                row.put("header", t.header());
                row.put("rows", t.rows());
                row.put("pageNum", t.pageNum());
                row.put("caption", t.caption());
            }
            case Block.Code c -> {
                row.put("lang", c.lang());
                row.put("text", c.text());
                row.put("pageNum", c.pageNum());
            }
            case Block.ImageRef i -> {
                row.put("alt", i.alt());
                row.put("pageNum", i.pageNum());
            }
            case Block.PageBreak b -> row.put("pageNum", b.pageNum());
        }
        return row;
    }

    @SuppressWarnings("unchecked")
    private Block fromRow(Map<String, Object> row) {
        String type = str(row.get("type"));
        int pageNum = num(row.get("pageNum"));
        if (type == null) {
            return null;
        }
        return switch (type) {
            case TYPE_HEADING -> new Block.Heading(num(row.get("level")), str(row.get("text")), pageNum,
                    Boolean.TRUE.equals(row.get("numbered")));
            case TYPE_PARAGRAPH -> new Block.Paragraph(str(row.get("text")), pageNum, str(row.get("indent")));
            case TYPE_TABLE -> new Block.Table(strList(row.get("header")), strMatrix(row.get("rows")), pageNum,
                    str(row.get("caption")));
            case TYPE_CODE -> new Block.Code(str(row.get("lang")), str(row.get("text")), pageNum);
            case TYPE_IMAGE -> new Block.ImageRef(str(row.get("alt")), pageNum);
            case TYPE_PAGE_BREAK -> new Block.PageBreak(pageNum);
            default -> null;
        };
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int num(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value == null) {
            return 0;
        }
        try {
            return (int) Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static List<String> strList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            out.add(item == null ? "" : String.valueOf(item));
        }
        return out;
    }

    private static List<List<String>> strMatrix(Object value) {
        if (!(value instanceof List<?> rows)) {
            return List.of();
        }
        List<List<String>> out = new ArrayList<>(rows.size());
        for (Object row : rows) {
            out.add(strList(row));
        }
        return out;
    }
}

package com.threadfit.glucopilot.ai.business.kb.parse.support;

import com.threadfit.glucopilot.ai.business.kb.parse.TextNormalizer;

import java.util.ArrayList;
import java.util.List;

/**
 * 表格装配：把"带合并单元格的行"整理成"等宽的二维网格"。
 *
 * <h2>为什么要展开合并单元格</h2>
 * docx 的合并单元格在 XML 里只出现一次，靠 {@code gridSpan=3} 声明它占了 3 列。
 * 如果不展开，下面这些都会错位：列数对不齐、切片时「表头 + 每 N 行」的列语义错位、
 * 运营在预览页看到的表格与 Word 里不一样。展开的做法是<b>把内容复制到被占的每一列</b>——
 * 检索时「格列美脲 | 磺脲类 | 2mg」与「格列美脲 | 磺脲类 | 2mg」（横跨两列）都读得通，
 * 比留空更不容易被误解。
 */
public final class TableBuilder {

    /** 单元格：文本 + 横跨列数（1 表示未合并）。 */
    public record Cell(String text, int span) {

        /**
         * 构造一个占一列的单元格。
         * @param text 单元格文本
         * @return 跨度为 1 的单元格
         * @param text 待处理文本（已规范化或待规范化，按方法说明）
         */
        public static Cell of(String text) {
            return new Cell(text, 1);
        }

        public Cell {
            if (span < 1) {
                span = 1;
            }
            text = text == null ? "" : TextNormalizer.normalizeLine(text);
        }
    }

    /** 装配结果：表头（可能为空）+ 数据行（等宽）。 */
    public record Result(List<String> header, List<List<String>> rows) {
    }

    private TableBuilder() {
    }

    /**
     * @param rawRows 原始行（每行的单元格可带横跨列数）
     * @param rawRows 表格原始单元格文本（可能含跨列）
     */
    public static Result build(List<List<Cell>> rawRows) {
        if (rawRows == null || rawRows.isEmpty()) {
            return new Result(List.of(), List.of());
        }
        List<List<String>> expanded = new ArrayList<>(rawRows.size());
        int width = 0;
        for (List<Cell> row : rawRows) {
            List<String> cells = new ArrayList<>();
            for (Cell cell : row) {
                cells.add(cell.text());
                for (int i = 1; i < cell.span(); i++) {
                    cells.add(cell.text());
                }
            }
            if (cells.isEmpty()) {
                continue;
            }
            // 列数以第一行为准：表格的列定义写在表头上，后面的行只能服从
            width = width == 0 ? cells.size() : width;
            expanded.add(cells);
        }
        if (expanded.isEmpty()) {
            return new Result(List.of(), List.of());
        }
        List<List<String>> normalized = new ArrayList<>(expanded.size());
        for (List<String> row : expanded) {
            normalized.add(fit(row, width));
        }
        // 全空行没有信息量（Word 里常用来做视觉分隔），去掉
        normalized.removeIf(row -> row.stream().allMatch(String::isEmpty));
        if (normalized.isEmpty()) {
            return new Result(List.of(), List.of());
        }
        if (normalized.size() == 1) {
            // 单行表格无法判断哪一行是表头；当数据行处理，避免"表头只有一行数据"的空表观感
            return new Result(List.of(), normalized);
        }
        List<String> header = normalized.get(0);
        List<List<String>> rows = normalized.subList(1, normalized.size());
        return new Result(header, List.copyOf(rows));
    }

    /**
     * 补齐/截断到指定列数。
     * @param row 单行数据（列名已对齐到字段）
     * @param width 表格列数（以第一行为准）
     */
    public static List<String> fit(List<String> row, int width) {
        List<String> out = new ArrayList<>(width);
        for (int i = 0; i < width; i++) {
            out.add(i < row.size() ? row.get(i) : "");
        }
        return out;
    }
}

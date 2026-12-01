package com.threadfit.glucopilot.ai.business.kb.parse.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 合并单元格展开是"等宽网格"的前提，错了会让切片按列取到错的单元格。
 */
class TableBuilderTest {

    @Test
    @DisplayName("表头横跨两列时应把内容复制到两列并保持行等宽")
    void expandsGridSpan() {
        TableBuilder.Result result = TableBuilder.build(List.of(
                List.of(new TableBuilder.Cell("药品", 2), TableBuilder.Cell.of("剂量")),
                List.of(TableBuilder.Cell.of("格列美脲"), TableBuilder.Cell.of("磺脲类"),
                        TableBuilder.Cell.of("2mg"))));

        assertThat(result.header()).containsExactly("药品", "药品", "剂量");
        assertThat(result.rows()).hasSize(1);
        assertThat(result.rows().get(0)).containsExactly("格列美脲", "磺脲类", "2mg");
    }

    @Test
    @DisplayName("短行应补空串，长行应截断到表头宽度")
    void fitsRowWidth() {
        TableBuilder.Result result = TableBuilder.build(List.of(
                List.of(TableBuilder.Cell.of("a"), TableBuilder.Cell.of("b")),
                List.of(TableBuilder.Cell.of("1")),
                List.of(TableBuilder.Cell.of("x"), TableBuilder.Cell.of("y"), TableBuilder.Cell.of("z"))));

        assertThat(result.header()).containsExactly("a", "b");
        assertThat(result.rows().get(0)).containsExactly("1", "");
        assertThat(result.rows().get(1)).containsExactly("x", "y");
    }

    @Test
    @DisplayName("只有一行时当数据行处理，不臆造表头")
    void singleRowHasNoHeader() {
        TableBuilder.Result result = TableBuilder.build(List.of(
                List.of(TableBuilder.Cell.of("仅一行"), TableBuilder.Cell.of("无表头"))));

        assertThat(result.header()).isEmpty();
        assertThat(result.rows()).hasSize(1);
    }

    @Test
    @DisplayName("全空行应被丢弃")
    void dropsEmptyRows() {
        TableBuilder.Result result = TableBuilder.build(List.of(
                List.of(TableBuilder.Cell.of("h1"), TableBuilder.Cell.of("h2")),
                List.of(TableBuilder.Cell.of(""), TableBuilder.Cell.of("")),
                List.of(TableBuilder.Cell.of("v1"), TableBuilder.Cell.of("v2"))));

        assertThat(result.rows()).hasSize(1);
        assertThat(result.rows().get(0)).containsExactly("v1", "v2");
    }
}

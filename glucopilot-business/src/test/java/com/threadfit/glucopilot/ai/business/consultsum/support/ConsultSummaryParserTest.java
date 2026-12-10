package com.threadfit.glucopilot.ai.business.consultsum.support;

import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** {@link ConsultSummaryParser} 的单元测试：覆盖宽容解析、收口校验与截断。 */
class ConsultSummaryParserTest {

    @Test
    void 解析完整字段() {
        String json = """
                {"chiefComplaint":"餐后血糖偏高","assessmentDigest":"医生评估为糖尿病前期",\
                "medicationActions":[{"action":"加药","drug":"二甲双胍","note":"每日两次"}],\
                "lifestyleActions":[{"action":"饮食","note":"控糖"}],\
                "followUp":"两周后复诊","redFlags":["低血糖风险"],"summaryText":"建议控制饮食并复诊"}""";
        ConsultSummaryResult r = ConsultSummaryParser.parse(json);
        assertEquals("餐后血糖偏高", r.chiefComplaint());
        assertEquals("医生评估为糖尿病前期", r.assessmentDigest());
        assertEquals("[{\"action\":\"加药\",\"drug\":\"二甲双胍\",\"note\":\"每日两次\"}]", r.medicationActionsJson());
        assertEquals("[{\"action\":\"饮食\",\"note\":\"控糖\"}]", r.lifestyleActionsJson());
        assertEquals("两周后复诊", r.followUp());
        assertEquals("[\"低血糖风险\"]", r.redFlagsJson());
        assertEquals("建议控制饮食并复诊", r.summaryText());
    }

    @Test
    void 剥掉围栏与前后缀() {
        String raw = "好的，结果如下：\n```json\n{\"chiefComplaint\":\"乏力\",\"summaryText\":\"建议复诊\"}\n```\n以上。";
        ConsultSummaryResult r = ConsultSummaryParser.parse(raw);
        assertEquals("乏力", r.chiefComplaint());
        assertEquals("建议复诊", r.summaryText());
    }

    @Test
    void 缺失数组字段按空数组处理() {
        String json = "{\"chiefComplaint\":\"主诉\",\"summaryText\":\"正文\"}";
        ConsultSummaryResult r = ConsultSummaryParser.parse(json);
        assertEquals("[]", r.medicationActionsJson());
        assertEquals("[]", r.lifestyleActionsJson());
        assertEquals("[]", r.redFlagsJson());
        assertEquals("", r.followUp());
        assertEquals("", r.assessmentDigest());
    }

    @Test
    void 缺少主诉或正文抛可重试异常() {
        ConsultSummaryException e1 = assertThrows(ConsultSummaryException.class,
                () -> ConsultSummaryParser.parse("{\"summaryText\":\"正文\"}"));
        assertEquals(false, e1.isPermanent());

        ConsultSummaryException e2 = assertThrows(ConsultSummaryException.class,
                () -> ConsultSummaryParser.parse("{\"chiefComplaint\":\"主诉\"}"));
        assertEquals(false, e2.isPermanent());
    }

    @Test
    void 非JSON抛可重试异常() {
        ConsultSummaryException e = assertThrows(ConsultSummaryException.class,
                () -> ConsultSummaryParser.parse("这不是 JSON"));
        assertEquals(false, e.isPermanent());
    }

    @Test
    void 空输入抛可重试异常() {
        ConsultSummaryException e = assertThrows(ConsultSummaryException.class,
                () -> ConsultSummaryParser.parse("   "));
        assertEquals(false, e.isPermanent());
    }

    @Test
    void 超长字段按上限截断() {
        String chief = "甲".repeat(120);
        String summary = "乙".repeat(400);
        String json = "{\"chiefComplaint\":\"" + chief + "\",\"summaryText\":\"" + summary + "\"}";
        ConsultSummaryResult r = ConsultSummaryParser.parse(json);
        assertEquals(80, r.chiefComplaint().length());
        assertEquals(300, r.summaryText().length());
    }
}

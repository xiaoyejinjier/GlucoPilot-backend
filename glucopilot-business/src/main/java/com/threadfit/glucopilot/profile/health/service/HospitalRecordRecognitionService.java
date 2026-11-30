package com.threadfit.glucopilot.profile.health.service;

import com.threadfit.glucopilot.ai.vision.VisionAnalyzer;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.profile.health.dto.HealthRecordDtos.Draft;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;

/** 识别只返回可编辑草稿，用户点击确认保存才会创建病例。 */
@Service
public class HospitalRecordRecognitionService {
    private final HealthRecordService records;
    private final VisionAnalyzer vision;
    private final ObjectMapper json;
    private final String prompt;

    public HospitalRecordRecognitionService(HealthRecordService records, VisionAnalyzer vision, ObjectMapper json)
            throws IOException {
        this.records = records;
        this.vision = vision;
        this.json = json;
        this.prompt = new ClassPathResource("prompts/hospital-record/transcribe.md")
                .getContentAsString(StandardCharsets.UTF_8);
    }

    public Draft recognize(long user, long mediaId) {
        var photo = records.ownedPhoto(user, mediaId);
        String raw = vision.transcribeDocument(photo, prompt);
        if (raw == null || raw.length() > 40000) throw unreadable();
        int from = raw.indexOf('{'), to = raw.lastIndexOf('}');
        if (from < 0 || to <= from) throw unreadable();
        try {
            var result = json.readTree(raw.substring(from, to + 1));
            String text = result.path("recordText").asText("").trim();
            if (text.isEmpty() || text.length() > 12000) throw unreadable();
            LocalDate date = null;
            try {
                date = LocalDate.parse(result.path("visitDate").asText(""));
                if (date.isBefore(LocalDate.of(1900, 1, 1))
                        || date.isAfter(LocalDate.now(ZoneId.of("Asia/Shanghai")))) date = null;
            } catch (java.time.format.DateTimeParseException ignored) {
                // 没有明确日期时保持空白，交由本人确认，不能用上传时间替代。
            }
            return new Draft(String.valueOf(mediaId), bounded(result.path("title").asText(""), 80),
                    bounded(result.path("hospital").asText(""), 120), bounded(result.path("doctorName").asText(""), 50),
                    date, text, "请对照原图核对就诊日期和全部文字，确认无误后保存");
        } catch (BizException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw unreadable();
        }
    }

    private static String bounded(String value, int max) {
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private BizException unreadable() {
        return new BizException(ErrorCode.BIZ_REJECTED, "未识别出清晰的单据文字，请重拍或手动填写");
    }
}

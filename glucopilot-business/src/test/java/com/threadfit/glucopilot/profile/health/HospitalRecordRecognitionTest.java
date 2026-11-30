package com.threadfit.glucopilot.profile.health;

import com.threadfit.glucopilot.ai.vision.VisionAnalyzer;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.file.entity.MediaFile;
import com.threadfit.glucopilot.profile.health.service.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HospitalRecordRecognitionTest {
    @Test void createsEditableDraftWithoutSavingAndNeverInventsMissingDate() throws Exception {
        var records = mock(HealthRecordService.class);
        var vision = mock(VisionAnalyzer.class);
        var photo = new MediaFile();
        when(records.ownedPhoto(1, 10)).thenReturn(photo);
        when(vision.transcribeDocument(eq(photo), anyString())).thenReturn("""
            {"title":"复诊","hospital":"测试医院","doctorName":"","visitDate":null,"recordText":"单据原文\n药名[无法辨认]"}
            """.replace("原文\n", "原文\\n"));
        var service = new HospitalRecordRecognitionService(records, vision, JsonMapper.builder().build());
        var draft = service.recognize(1, 10);
        assertNull(draft.visitDate());
        assertEquals("复诊", draft.title());
        assertEquals("单据原文\n药名[无法辨认]", draft.recordText());
        verify(records).ownedPhoto(1, 10);
        verifyNoMoreInteractions(records);
        verify(vision).transcribeDocument(eq(photo), contains("不补写"));
    }

    @Test void rejectsUnreadableOrMalformedResponsesAndDoesNotCallModelForForeignPhoto() throws Exception {
        var records = mock(HealthRecordService.class);
        var vision = mock(VisionAnalyzer.class);
        var photo = new MediaFile();
        when(records.ownedPhoto(1, 10)).thenReturn(photo);
        var service = new HospitalRecordRecognitionService(records, vision, JsonMapper.builder().build());
        for (String raw : new String[]{"", "not JSON", "{}", "{\"recordText\":\"\"}", "{"}) {
            when(vision.transcribeDocument(eq(photo), anyString())).thenReturn(raw);
            assertThrows(BizException.class, () -> service.recognize(1, 10));
        }
        clearInvocations(vision);
        when(records.ownedPhoto(2, 10)).thenThrow(new BizException(com.threadfit.glucopilot.common.api.ErrorCode.NOT_FOUND));
        assertThrows(BizException.class, () -> service.recognize(2, 10));
        verifyNoInteractions(vision);
    }

    @Test void acceptsClearDateAndLeavesFutureDateForUserToCorrect() throws Exception {
        var records = mock(HealthRecordService.class);
        var vision = mock(VisionAnalyzer.class);
        var photo = new MediaFile();
        when(records.ownedPhoto(1, 10)).thenReturn(photo);
        var service = new HospitalRecordRecognitionService(records, vision, JsonMapper.builder().build());
        when(vision.transcribeDocument(eq(photo), anyString())).thenReturn("{\"recordText\":\"Original\",\"visitDate\":\"2020-02-01\"}");
        assertEquals("2020-02-01", service.recognize(1, 10).visitDate().toString());
        when(vision.transcribeDocument(eq(photo), anyString())).thenReturn("{\"recordText\":\"Original\",\"visitDate\":\"2999-02-01\"}");
        assertNull(service.recognize(1, 10).visitDate());
    }
}

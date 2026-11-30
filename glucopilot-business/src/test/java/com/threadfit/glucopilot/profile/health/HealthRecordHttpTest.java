package com.threadfit.glucopilot.profile.health;

import com.threadfit.glucopilot.common.api.*;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.common.exception.GlobalExceptionHandler;
import com.threadfit.glucopilot.profile.health.controller.HealthRecordController;
import com.threadfit.glucopilot.profile.health.service.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class HealthRecordHttpTest {
    HealthRecordService service;
    HospitalRecordRecognitionService recognition;
    MockMvc mvc;
    @BeforeEach void setup() {
        RequestContext.clear();
        service = mock(HealthRecordService.class);
        recognition = mock(HospitalRecordRecognitionService.class);
        mvc = MockMvcBuilders.standaloneSetup(new HealthRecordController(service, recognition))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }
    @AfterEach void clear() { RequestContext.clear(); }

    @Test void anonymousCannotReadListOrRecognizePhoto() throws Exception {
        assertEquals(401, mvc.perform(get("/api/v1/health-records")).andReturn().getResponse().getStatus());
        assertEquals(401, mvc.perform(post("/api/v1/health-records/hospital/recognitions")
                .contentType(MediaType.APPLICATION_JSON).content("{\"mediaId\":10}")).andReturn().getResponse().getStatus());
        verifyNoInteractions(service, recognition);
    }

    @Test void listUsesAuthenticatedIdentityAndSensitiveResponsesHaveNoStore() throws Exception {
        RequestContext.setUserId(1L);
        when(service.list(eq(1L), eq("HOSPITAL"), any())).thenReturn(PageResult.empty(1, 10));
        var response = mvc.perform(get("/api/v1/health-records").param("source", "HOSPITAL")
                .param("user", "2").param("pageSize", "10")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        verify(service).list(eq(1L), eq("HOSPITAL"), argThat(p -> p.getPageSize() == 10));
        when(service.image(1, 10)).thenReturn(new HealthRecordService.Image(new byte[]{1, 2, 3}, "image/png"));
        response = mvc.perform(get("/api/v1/health-record-media/10")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        assertEquals("image/png", response.getContentType());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertArrayEquals(new byte[]{1, 2, 3}, response.getContentAsByteArray());
    }

    @Test void invalidBodyAndPageAreRejectedBeforeBusinessWrites() throws Exception {
        RequestContext.setUserId(1L);
        assertEquals(400, mvc.perform(post("/api/v1/health-records/hospital").contentType(MediaType.APPLICATION_JSON)
                .content("{\"clientRequestId\":\"x\",\"mediaId\":10,\"title\":\"\",\"recordText\":\"\",\"visitDate\":\"2999-01-01\"}"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/api/v1/health-records").param("pageSize", "101"))
                .andReturn().getResponse().getStatus());
        verifyNoInteractions(service, recognition);
    }
}

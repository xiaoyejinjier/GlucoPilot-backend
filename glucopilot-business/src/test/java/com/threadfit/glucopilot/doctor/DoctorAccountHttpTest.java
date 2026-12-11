package com.threadfit.glucopilot.doctor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.threadfit.glucopilot.doctor.controller.DoctorAccountController;
import com.threadfit.glucopilot.doctor.dto.DoctorPortalDtos.UpdateAccount;
import com.threadfit.glucopilot.doctor.service.DoctorPortalService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 验证账号写接口的管理员边界、绑定快照和请求校验。 */
class DoctorAccountHttpTest {
    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void onlyAdministratorsWithAccountPermissionCanModifyAndDelete() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            var controller = context.getBean(DoctorAccountController.class);
            var service = context.getBean(DoctorPortalService.class);
            for (String[] authorities :
                    new String[][] {{}, {"ROLE_doctor", "doctor:account:manage"}, {"ROLE_admin"}}) {
                SecurityContextHolder.getContext()
                        .setAuthentication(
                                new TestingAuthenticationToken("operator", "unused", authorities));
                assertThrows(AccessDeniedException.class, () -> controller.delete(20, 7));
                assertThrows(
                        AccessDeniedException.class,
                        () -> controller.update(20, new UpdateAccount(1, null, "doctor_new", 7L)));
            }
            verifyNoInteractions(service);
            authenticateAdmin();
            controller.delete(20, 7);
            verify(service).delete(20, 7);
        }
    }

    @Test
    void deleteRequiresBindingIdAndEditValidatesUsernameAndState() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            authenticateAdmin();
            var mvc =
                    MockMvcBuilders.standaloneSetup(context.getBean(DoctorAccountController.class))
                            .build();
            var service = context.getBean(DoctorPortalService.class);
            assertEquals(
                    400,
                    mvc.perform(delete("/admin/v1/doctor-accounts/20"))
                            .andReturn()
                            .getResponse()
                            .getStatus());
            assertEquals(
                    400,
                    mvc.perform(
                                    put("/admin/v1/doctor-accounts/20")
                                            .contentType("application/json")
                                            .content(
                                                    "{\"username\":\"bad"
                                                        + " name\",\"status\":1,\"opsId\":7}"))
                            .andReturn()
                            .getResponse()
                            .getStatus());
            assertEquals(
                    400,
                    mvc.perform(
                                    put("/admin/v1/doctor-accounts/20")
                                            .contentType("application/json")
                                            .content(
                                                    "{\"username\":\"doctor_new\",\"status\":3,\"opsId\":7}"))
                            .andReturn()
                            .getResponse()
                            .getStatus());
            verifyNoInteractions(service);
            assertEquals(
                    200,
                    mvc.perform(
                                    put("/admin/v1/doctor-accounts/20")
                                            .contentType("application/json")
                                            .content(
                                                    "{\"username\":\"doctor_new\",\"status\":1,\"opsId\":7}"))
                            .andReturn()
                            .getResponse()
                            .getStatus());
            verify(service).update(20, new UpdateAccount(1, null, "doctor_new", 7L));
            assertEquals(
                    200,
                    mvc.perform(delete("/admin/v1/doctor-accounts/20").param("opsId", "7"))
                            .andReturn()
                            .getResponse()
                            .getStatus());
            verify(service).delete(20, 7);
        }
    }

    private void authenticateAdmin() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new TestingAuthenticationToken(
                                "administrator", "unused", "ROLE_admin", "doctor:account:manage"));
    }

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean
        DoctorPortalService service() {
            return mock(DoctorPortalService.class);
        }

        @Bean
        DoctorAccountController controller(DoctorPortalService service) {
            return new DoctorAccountController(service);
        }

        @Bean("ss")
        Gate gate() {
            return new Gate();
        }
    }

    public static class Gate {
        public boolean hasRole(String role) {
            return hasPermi("ROLE_" + role);
        }

        public boolean hasPermi(String permission) {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            return auth != null
                    && auth.getAuthorities().stream()
                            .anyMatch(a -> permission.equals(a.getAuthority()));
        }
    }
}

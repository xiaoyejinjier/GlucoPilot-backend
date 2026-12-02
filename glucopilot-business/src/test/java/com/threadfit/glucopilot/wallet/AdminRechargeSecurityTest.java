package com.threadfit.glucopilot.wallet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.framework.web.service.PermissionService;
import com.threadfit.glucopilot.wallet.controller.AdminRechargeController;
import com.threadfit.glucopilot.wallet.dto.WalletDtos;
import com.threadfit.glucopilot.wallet.service.AdminRechargeService;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 使用真实方法权限代理验证充值记录不能因知晓用户ID而越权查询。 */
class AdminRechargeSecurityTest {
    @Configuration
    @EnableMethodSecurity
    static class Beans {
        @Bean
        AdminRechargeService recharges() {
            return mock(AdminRechargeService.class);
        }

        @Bean
        AdminRechargeController controller(AdminRechargeService recharges) {
            return new AdminRechargeController(recharges);
        }

        @Bean(name = "ss")
        PermissionService permissionService() {
            return new PermissionService();
        }
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void requiresUserManagementPermissionBeforeReadingFinancialRecords() {
        try (var context = new AnnotationConfigApplicationContext(Beans.class)) {
            var controller = context.getBean(AdminRechargeController.class);
            var service = context.getBean(AdminRechargeService.class);
            RequestContextHolder.setRequestAttributes(
                    new ServletRequestAttributes(new MockHttpServletRequest()));
            var unauthenticated = assertThrows(ServiceException.class,
                    () -> controller.page(1L, new WalletDtos.OrderQuery()));
            assertEquals(401, unauthenticated.getCode());

            login(Set.of("doctor:workbench:view"));
            assertThrows(AccessDeniedException.class,
                    () -> controller.page(1L, new WalletDtos.OrderQuery()));
            verifyNoInteractions(service);

            login(Set.of("user:manage"));
            assertDoesNotThrow(() -> controller.page(1L, new WalletDtos.OrderQuery()));
            verify(service).page(eq(1L), any(WalletDtos.OrderQuery.class));
        }
    }

    private void login(Set<String> permissions) {
        var user = new SysUser();
        user.setUserId(12L);
        var login = new LoginUser();
        login.setUser(user);
        login.setUserId(12L);
        login.setPermissions(permissions);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }
}

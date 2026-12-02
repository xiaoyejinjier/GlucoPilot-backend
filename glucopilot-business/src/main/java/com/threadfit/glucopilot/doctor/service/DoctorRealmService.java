package com.threadfit.glucopilot.doctor.service;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.threadfit.glucopilot.doctor.mapper.DoctorPortalMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * 医生后台边界：即使错误地加了其他角色，也不能获得原管理员业务的访问权限。
 *
 * <p>知识库审阅是医生岗的一部分（医学内容必须由有执照的人签字），所以
 * {@code ai:kb:view} / {@code ai:kb:admin} 加进了白名单；除此之外医生的权限集合
 * 仍被裁到这三个业务点，{@code *:*:*} 之类的越权授予照旧被剥掉。
 */
@Service
@RequiredArgsConstructor
public class DoctorRealmService {
    public static final Set<String> PERMISSIONS =
            Set.of("doctor:workbench:view", "doctor:consultation:manage", "doctor:income:view",
                    "ai:kb:view", "ai:kb:admin");

    /** 知识库端点的前缀：医生只允许读、审阅、下架，不能建文档/传版本/改正文。 */
    private static final String KB_PREFIX = "/admin/v1/ai/kb/docs";

    private final DoctorPortalMapper mapper;

    public boolean restricted(long ops, SysUser user) {
        return (mapper.bindingExists(ops)
                || (user.getRoles() != null
                        && user.getRoles().stream()
                                .anyMatch(
                                        r ->
                                                "doctor".equals(r.getRoleKey())
                                                        && "0".equals(r.getStatus()))));
    }

    public Set<String> grants(long ops, SysUser user, Set<String> granted) {
        return restricted(ops, user)
                ? granted.stream().filter(PERMISSIONS::contains).collect(Collectors.toSet())
                : granted;
    }

    public boolean allowed(String method, String path) {
        if (path.startsWith(KB_PREFIX)) {
            // 医生在知识库里的动作只有三种：看（含预览/切片/待审队列）、审阅、下架。
            // 建文档、上传版本、块级改正文都属于"编写"，留给运营，医生不参与写作
            return "GET".equals(method)
                    || ("POST".equals(method) && (path.endsWith("/review") || path.endsWith("/archive")));
        }
        return path.startsWith("/admin/v1/doctor/")
                || ("GET".equals(method)
                        && Set.of("/admin/v1/system/user-info", "/admin/v1/system/menus")
                                .contains(path))
                || ("DELETE".equals(method) && "/admin/v1/auth/sessions/current".equals(path))
                || ("POST".equals(method) && "/admin/v1/auth/sessions".equals(path));
    }
}

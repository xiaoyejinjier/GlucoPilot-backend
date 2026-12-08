package com.threadfit.glucopilot.ai.business.kb.doc.support;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 审阅人资格校验：知识库的医学内容必须有医生签字，运营只能提交。
 *
 * <h2>为什么不是"有权限就能审"</h2>
 * 权限点 {@code ai:kb:admin} 只说明"这个人被允许做审核动作"，不说明"他有资格判断医学内容"。
 * 设计里定的是：审阅人必须是<b>已通过认证的医生</b>（{@code consultation_doctor.status='APPROVED'}），
 * 且不能是提交人自己。这条断言放在服务端，不能只靠前端不给按钮——权限点可以授给任何角色，
 * 而"是不是医生"是数据事实。
 *
 * <h2>为什么直接用 JdbcTemplate</h2>
 * 只查一个 {@code COUNT(*)}，为此在 ai 模块里引一个医生域的 Mapper 会让模块边界变糊
 * （ai 不该认识 consultation 的实体）。一行 SQL 换取边界干净，值这个代价。
 */
@Slf4j
@Component
@RequiredArgsConstructor
    /**
     * <p>审阅资格校验：这个人是不是"已通过认证的医生"。</p>
     * <p>为什么要单独查一次库：权限点 {@code ai:kb:admin} 只说明"被允许做这个动作"，
     * 不说明"有资格判断医学内容"。资格的唯一真相是 {@code consultation_doctor.status = 'APPROVED'}。
     * 直接用 {@code JdbcTemplate} 查而不注入 doctor 域的 Mapper，是为了让 kb 模块不依赖
     * 对话/医生模块的持久层（边界更干净）。</p>
     */
public class KbReviewerGuard {

    private final JdbcTemplate jdbc;

    /**
     * 该用户是否已通过医生认证。
     * @param userId 用户 ID（`user_account.id`）
     */
    public boolean approvedDoctor(Long userId) {
        if (userId == null) {
            return false;
        }
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM consultation_doctor WHERE user_id = ? AND status = 'APPROVED'",
                Integer.class,
                userId);
        return count != null && count > 0;
    }
}

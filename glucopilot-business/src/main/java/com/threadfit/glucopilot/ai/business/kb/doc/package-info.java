/**
 * 知识库管理端（文档 → 版本 → 解析 → 块级修订 → 提交 → 审阅 → 发布）。
 *
 * <h2>它负责什么</h2>
 * <ul>
 *   <li>{@code controller}：一组管理端接口，权限点 {@code ai:kb:view / manage / admin} 三档；</li>
 *   <li>{@code service}：状态机（DRAFT → IN_REVIEW → PUBLISHED → ARCHIVED）与发布时投递索引任务；</li>
 *   <li>{@code support}：块序列编解码（{@code blocks_json}）、块级修订校验、医学关键信息比对；</li>
 *   <li>{@code dto}：请求/响应模型，刻意不含"整篇保存"。</li>
 * </ul>
 *
 * <h2>它不负责什么</h2>
 * 解析（{@code kb.parse}）、切片（{@code kb.chunk}）、向量化与写 PG（{@code kb.index}）、
 * 向量检索（{@code kb.vector}）都是独立组件。这一层只做"编排 + 状态 + 留痕"，
 * 所以它能被替换（换成医生端提交同样的状态机）而不动下面的四层。
 */
package com.threadfit.glucopilot.ai.business.kb.doc;

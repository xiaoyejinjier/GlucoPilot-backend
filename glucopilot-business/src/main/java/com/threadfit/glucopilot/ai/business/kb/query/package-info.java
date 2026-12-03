/**
 * 知识库检索的“事后视角”：把每次检索落成审计行（{@code kb_query_log}），并提供只读查询。
 *
 * <p>与 {@code kb.retrieve} 的分工：retrieve 只负责“这一次给出哪几块”，
 * query 负责“这一堆检索长期看对不对”。两者刻意不互相依赖——记录器读的是检索结果的快照，
 * 而不是反过来影响检索。
 */
package com.threadfit.glucopilot.ai.business.kb.query;

/**
 * 向量索引的读写口（{@link com.threadfit.glucopilot.ai.business.kb.vector.KbVectorStore}）及其两种实现。
 *
 * <ul>
 *   <li>{@code PgVectorStore}：生产用，PostgreSQL + pgvector，独立连接池；</li>
 *   <li>{@code InMemoryVectorStore}：单测与无 PG 环境用，进程内暴力余弦。</li>
 * </ul>
 *
 * <p>这一层只回答"哪几个 chunk 与这句话最像"，不回答"这句话该不该检索"、
 * "命中之后怎么回答"——后者属于检索服务与对话编排，混进来会让人分不清
 * 一个 bug 出在索引、检索策略，还是提示词。</p>
 */
package com.threadfit.glucopilot.ai.business.kb.vector;

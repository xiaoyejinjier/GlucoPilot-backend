/**
 * 知识库的向量化出口。
 *
 * <p>这一层只回答一个问题：<b>这段文本的向量是多少</b>。它不碰数据库、不读提示词、
 * 不认识 chunk，也不决定重试——重试策略属于离线索引管道（见
 * {@code ai.business.kb.index}），失败分类由 {@link com.threadfit.glucopilot.ai.business.kb.embed.EmbeddingFailure}
 * 表达，管道据此写 {@code kb_index_task.error_code}。</p>
 *
 * <p>为什么单独开一个包而不是塞进 {@code ai.model}：{@code ai.model} 管的是「ChaoModel/EmbeddingModel
 * 怎么按场景选出来」，与知识库无关；知识库这边只消费「一个能向量化的对象」。
 * 依赖方向是 kb → model（单向），反过来会让模型运行时知道知识库的存在。</p>
 */
package com.threadfit.glucopilot.ai.business.kb.embed;

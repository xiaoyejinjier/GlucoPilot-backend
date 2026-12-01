/**
 * <p>解析层：把一份文档还原成结构块序列。</p>
 * <p>入口是 ParserRegistry（判格式 + 校验 + 分发）；各格式解析器（pdf/docx/markdown/txt）只做结构还原，不切分、不算 token。</p>
 * <p>纯函数：不读库、不调模型、不依赖 Spring 上下文，便于重放与单测。</p>
 */
package com.threadfit.glucopilot.ai.business.kb.parse;

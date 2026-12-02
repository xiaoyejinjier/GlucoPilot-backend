/**
 * 在线检索：双路召回（ngram 词法 + PG 向量）、RRF 融合、回源校验、裁剪。
 *
 * <p>这里只回答「哪几块最可能相关」，不生成答案；答案由对话模型基于 {@code KbPassage} 自己组织，
 * 所以这一层的输出必须带得出处（标题 + 面包屑 + 块 id），否则模型无法引用、人也无法复核。
 */
package com.threadfit.glucopilot.ai.business.kb.retrieve;

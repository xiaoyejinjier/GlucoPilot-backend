
/**
 * <p>切片层：把块序列切成检索单元（kb_chunk 的来源）。</p>
 * <p>契约是纯函数：同一份块序列 + 同一套参数必须得到完全相同的切点与 contentHash，否则重建索引会让向量全废。</p>
 */
package com.threadfit.glucopilot.ai.business.kb.chunk;

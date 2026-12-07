package com.threadfit.glucopilot.ai.config.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 知识库配置（前缀 {@code ai.kb}）。
 *
 * <p>与 {@link AIProperties}（{@code ai.*}）分开是本轮的有意选择：知识库是一块独立能力，
 * 有自己的一套开关（是否启用、向量后端、embedding 模型）；塞进 {@code AIProperties}
 * 会让那个类继续膨胀，也会让"知识库没上线"和"AI 主体没配置"两件事共用同一个开关。</p>
 *
 * <h2>为什么默认 {@code enabled=false}</h2>
 * 知识库是渐进落地的：表、管道、工具逐批上线。默认关闭意味着<b>现有部署与全部单测不受影响</b>，
 * 打开它的环境必须显式配 {@code ai.kb.enabled=true}，并且要能连上向量库——
 * 这是一种"默认安全"的姿势，而不是让所有环境都去尝试连一个可能不存在的库。
 *
 * <h2>为什么 {@code vector.backend} 默认 {@code memory}</h2>
 * 与 {@code AiLeaseGuard}（Redisson / 进程内）同一套思路：单测与本地无 PG 环境用进程内余弦，
 * 生产用 pgvector。两个实现同接口、启动期二选一，消费方不感知。
 */
@Data
@Component
@ConfigurationProperties(prefix = "ai.kb")
public class AiKbProperties {

    /** 总开关：关闭时 {@code KbVectorStore} 等知识库 Bean 都不会创建。 */
    private boolean enabled = false;

    private Embed embed = new Embed();

    private Vector vector = new Vector();

    private Index index = new Index();

    private Retrieve retrieve = new Retrieve();

    /**
     * 检索期的相关性下限。
     *
     * <p>为什么需要它：库里只有一篇文档时，词法（ngram）与向量两路都"总能凑满 top-k"——
     * 拿"睡眠呼吸暂停"去查《二甲双胍用药说明》，照样返回 lex=1 vec=5、注入 2 块。
     * 没有下限，模型拿到的是"看起来命中了、其实不沾边"的原文，回答反而更像有依据。
     *
     * <p>为什么是两个参数而不是一个：两路证据的性质不同。向量是余弦相似度（可比、有绝对量纲），
     * 词法是 ngram 命中（分数随语料缩放、不可比），只能用"查询与正文的字符二元组重合数"当证据。
     */
    @Data
    public static class Retrieve {

        /**
         * 向量路证据：余弦相似度不低于这个值才算"相关"。
         * <p>0.32 的取法：同义改写的实测相似度在 0.8 以上，同一主题不同说法多在 0.45~0.7，
         * 完全无关的常态在 0.05~0.25。落在 0.3 附近是"宁可多留一条"的保守值——
         * 下限压太低等于没有，压太高会把真命中也筛掉（漏答比多给一条更难排查）。</p>
         */
        private double minVectorSimilarity = 0.32;

        /**
         * 词法路证据：查询与正文的字符二元组重合数不低于这个值才算"相关"。
         * <p>取 2：中文查询切二元组后，只重合 1 组基本是"共用了一个常见词"（例如都出现了"血糖"），
         * 重合 2 组才像真的在说同一件事。查询本身短于 4 个字符时自动退化为 1（否则必然被筛空）。</p>
         */
        private int minQueryOverlap = 2;

        private Rerank rerank = new Rerank();

        /**
         * 重排（listwise，用底模 flash）。
         *
         * <p>为什么默认开：评测显示召回已饱和（20/20），瓶颈是「名次」与「干净度」——
         * 20 题里有 2 题首个命中排第 2，且 citationAcc 已经顶到结构上限。重排是唯一能在
         * 不增加候选数的前提下改善名次的手段，代价是一次 flash 调用（实测 0.8~1.5 秒）。</p>
         *
         * <p>为什么要 {@code candidates} 比 topK 大：重排的价值来自「把排第 5 的对块提到第 1」，
         * 手上只有 topK 条时它只能原地打转。</p>
         */
        @Data
        public static class Rerank {

            /** 总开关。关掉即退回纯 RRF 顺序（评测里用来对比开关效果）。 */
            private boolean enabled = true;

            /**
             * 送进重排器的候选条数（去重后、按融合分取前 N）。
             * <p>取 12：候选越多越准，但提示词里每条 ≈160 字，12 条约 2k 输入 token；
             * 再往上加，延迟与费用增长快于收益。</p>
             */
            private int candidates = 12;
        }
    }

    /** 向量化参数。 */
    @Data
    public static class Embed {

        /**
         * 模型标识，用作 {@code kb_chunk_vec.embed_model} 的取值。
         * <p>换模型 = 全量重建，所以它与维度一起被写进每一行，检索时按它过滤——
         * 不同模型产生的向量永不同场比较。</p>
         */
        private String model = "text-embedding-v3";

        /** 维度，必须与 {@code kb_chunk_vec.embedding vector(1024)} 的声明一致。 */
        private int dim = 1024;

        /**
         * 一次请求最多带多少段文本。
         * <p>取 10：中文长段落后单条就可能吃掉几百 token，10 条一批既摊薄 RTT、又不撞厂商限流
         * （百炼上限 25 条 / OpenAI 2048 条，我们不需要贴着上限走）。</p>
         */
        private int textsPerRequest = 10;
    }

    /** 向量存储。 */
    @Data
    public static class Vector {

        /** {@code pg} = PostgreSQL + pgvector；{@code memory} = 进程内暴力余弦（单测/无 PG 环境）。 */
        private String backend = "memory";

        /**
         * HNSW 查询期召回宽度（{@code hnsw.ef_search}）。
         * <p>越大越准越慢：40 是 pgvector 默认值，在 1e4 量级下 recall 已经够用。</p>
         */
        private int efSearch = 40;

        private Pg pg = new Pg();
    }

    /** PostgreSQL 连接参数。 */
    @Data
    public static class Pg {

        /** 形如 {@code jdbc:postgresql://host:1188/glucopilot_vector}。 */
        private String url;

        private String username;

        private String password;

        /** schema 名，只允许小写字母/数字/下划线；会做格式校验后拼进 SQL。 */
        private String schema = "vector_store";

        /**
         * 连接池上限。刻意很小（默认 5）：向量检索是低频路径，
         * 而 PG 实例的 {@code max_connections} 只有 30，不值得为它开大池。
         */
        private int poolSize = 5;

        /** 取连接的超时。检索路径档在用户问题前面，快失败好过长时间挂住。 */
        private int connectionTimeoutMs = 3000;
    }

    /** 离线索引管道。 */
    @Data
    public static class Index {

        /**
         * 一轮处理多少块：既是 embedding 的批大小，也是 PG upsert 与置 READY 的批大小。
         * <p>取 50：一批 50 块 × 512 汉字 ≈ 1.8 万 token，正好是 embedding 接口一次舒服的量；
         * 批越大，崩溃时重做的量越大（只重做当前批），批太小则往返次数上来。</p>
         */
        private int batchSize = 50;

        /**
         * 任务租约（秒）。
         * <p>要覆盖"最慢的一份文档"：解析 30MB PDF + 切块 + 几十批向量化。
         * 900 秒是给足余量又不至于让崩溃的任务卡住一小时。</p>
         */
        private int leaseSeconds = 900;

        /** 单任务最多尝试次数，与 {@code kb_index_task.max_attempt} 的默认值保持一致。 */
        private int maxAttempt = 3;
    }
}

package com.threadfit.glucopilot.ai.config;

import com.threadfit.glucopilot.ai.business.kb.chunk.SectionChunker;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDocVersion;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbIndexTaskMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbMedicalTermMapper;
import com.threadfit.glucopilot.ai.business.kb.doc.service.KbDocumentService;
import com.threadfit.glucopilot.ai.business.kb.doc.service.impl.KbDocumentServiceImpl;
import com.threadfit.glucopilot.ai.business.kb.doc.support.BlockEditValidator;
import com.threadfit.glucopilot.ai.business.kb.doc.support.KbBlockCodec;
import com.threadfit.glucopilot.ai.business.kb.doc.support.KbReviewerGuard;
import com.threadfit.glucopilot.ai.business.kb.embed.KbEmbeddingClient;
import com.threadfit.glucopilot.ai.business.kb.index.mq.KbIndexJobHandler;
import com.threadfit.glucopilot.ai.business.kb.index.mq.KbIndexJobs;
import com.threadfit.glucopilot.ai.business.kb.index.mq.KbIndexListener;
import com.threadfit.glucopilot.ai.business.kb.index.mq.KbIndexReconcileSource;
import com.threadfit.glucopilot.ai.business.kb.index.service.KbIndexPipelineService;
import com.threadfit.glucopilot.ai.business.kb.index.service.impl.KbIndexPipelineServiceImpl;
import com.threadfit.glucopilot.ai.business.kb.index.service.impl.KbIndexWriter;
import com.threadfit.glucopilot.ai.business.kb.index.support.KbDocumentSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserRegistry;
import com.threadfit.glucopilot.ai.business.kb.vector.InMemoryVectorStore;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVectorStore;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import com.threadfit.glucopilot.common.audit.OpsAuditRecorder;
import com.threadfit.glucopilot.common.mq.job.JobListener;
import com.threadfit.glucopilot.file.storage.ObjectStorageService;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证真实知识库服务在总开关关闭和开启时的Spring装配。
 * 不连接数据库、消息队列或模型，重点覆盖缺少可选向量Bean时仍可启动及任务暂停边界。
 */
class KbFeatureStartupTest {

    /** 文档管理 + 索引链路全装配（总开关打开时用）。 */
    private final ApplicationContextRunner runner = runnerWith(KbVectorConfig.class, KbDocumentServiceImpl.class,
            KbIndexPipelineServiceImpl.class, KbIndexJobHandler.class,
            KbIndexReconcileSource.class, KbIndexListener.class);

    /**
     * 只装配「文档管理」这一段：索引链路需要 KbEmbeddingClient/KbVectorStore，本用例要验的恰恰是
     * 「没有向量存储时下架照样成功」，所以不能把索引链路拉进来。
     */
    private ApplicationContextRunner documentOnlyRunner() {
        return runnerWith(KbVectorConfig.class, KbDocumentServiceImpl.class);
    }

    private ApplicationContextRunner runnerWith(Class<?>... configs) {
        return new ApplicationContextRunner()
            .withUserConfiguration(configs)
            .withBean(AiKbProperties.class, AiKbProperties::new)
            .withBean(KbDocMapper.class, () -> mock(KbDocMapper.class))
            .withBean(KbDocVersionMapper.class, () -> mock(KbDocVersionMapper.class))
            .withBean(KbIndexTaskMapper.class, () -> mock(KbIndexTaskMapper.class))
            .withBean(KbMedicalTermMapper.class, () -> mock(KbMedicalTermMapper.class))
            .withBean(KbChunkMapper.class, () -> mock(KbChunkMapper.class))
            .withBean(ParserRegistry.class, () -> mock(ParserRegistry.class))
            .withBean(KbBlockCodec.class, () -> mock(KbBlockCodec.class))
            .withBean(BlockEditValidator.class, () -> mock(BlockEditValidator.class))
            .withBean(SectionChunker.class, SectionChunker::new)
            .withBean(KbDocumentSource.class, () -> mock(KbDocumentSource.class))
            .withBean(ObjectStorageService.class, () -> mock(ObjectStorageService.class))
            .withBean(KbIndexJobs.class, () -> mock(KbIndexJobs.class))
            .withBean(OpsAuditRecorder.class, () -> mock(OpsAuditRecorder.class))
            .withBean(KbReviewerGuard.class, () -> mock(KbReviewerGuard.class))
            .withBean(KbIndexWriter.class, () -> mock(KbIndexWriter.class))
            .withBean(JobListener.class, () -> mock(JobListener.class));
    }

    @Test
    void missingSwitchStartsWithoutVectorOrEmbeddingAndDoesNotConsumeJobs() {
        runner.run(context -> {
            // 总开关缺省即关闭：文档管理也一起下线，不留「AI 关着但还能传文档」的半开状态
            assertThat(context).hasNotFailed().doesNotHaveBean(KbDocumentService.class);
            assertThat(context).doesNotHaveBean(KbVectorStore.class)
                    .doesNotHaveBean(KbEmbeddingClient.class)
                    .doesNotHaveBean(KbIndexPipelineService.class)
                    .doesNotHaveBean(KbIndexJobHandler.class)
                    .doesNotHaveBean(KbIndexReconcileSource.class)
                    .doesNotHaveBean(KbIndexListener.class);
        });
    }

    @Test
    void explicitDisabledStartsEvenWhenPgBackendIsSelectedWithoutCredentials() {
        runner.withPropertyValues("ai.kb.enabled=false", "ai.kb.vector.backend=pg")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(KbDocumentService.class);
                    assertThat(context).doesNotHaveBean(KbPgPool.class)
                            .doesNotHaveBean(KbVectorStore.class)
                            .doesNotHaveBean(KbIndexPipelineService.class)
                            .doesNotHaveBean(KbIndexListener.class);
                });
    }

    @Test
    void enabledMemoryBackendWiresIndexingAndListenerWithDefaultMqSwitch() {
        runner.withPropertyValues("ai.kb.enabled=true", "ai.kb.vector.backend=memory")
                .withBean(KbEmbeddingClient.class, () -> mock(KbEmbeddingClient.class))
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(KbDocumentService.class)
                            .hasSingleBean(KbVectorStore.class).hasSingleBean(KbIndexPipelineService.class)
                            .hasSingleBean(KbIndexJobHandler.class).hasSingleBean(KbIndexReconcileSource.class)
                            .hasSingleBean(KbIndexListener.class);
                    assertThat(context.getBean(KbVectorStore.class)).isInstanceOf(InMemoryVectorStore.class);
                });
    }

    @Test
    void mqDisabledKeepsIndexServiceButDoesNotCreateListener() {
        runner.withPropertyValues("ai.kb.enabled=true", "glucopilot.mq.jobs.enabled=false")
                .withBean(KbEmbeddingClient.class, () -> mock(KbEmbeddingClient.class))
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(KbIndexPipelineService.class)
                            .doesNotHaveBean(KbIndexListener.class);
                });
    }

    @Test
    void archiveWithoutVectorBackendStillArchivesAndDoesNotClaimVectorsWerePurged() {
        // 文档管理本身要求总开关打开；backend=none 才真的没有 KbVectorStore（memory 是 matchIfMissing 默认）
        documentOnlyRunner().withPropertyValues("ai.kb.enabled=true", "ai.kb.vector.backend=none").run(context -> {
            assertThat(context).hasNotFailed();
            KbDocVersionMapper mapper = context.getBean(KbDocVersionMapper.class);
            KbDocVersion version = new KbDocVersion();
            version.setId(11L);
            version.setDocId(7L);
            version.setDocVersion(1);
            version.setReviewState("PUBLISHED");
            when(mapper.selectFull(7L, 1)).thenReturn(version);
            when(mapper.markArchived(eq(11L), any())).thenAnswer(invocation -> {
                version.setReviewState("ARCHIVED");
                return 1;
            });

            var result = context.getBean(KbDocumentService.class).archive(7L, 1, 99L);

            assertThat(result.reviewState()).isEqualTo("ARCHIVED");
            verify(context.getBean(OpsAuditRecorder.class)).record(
                    eq("kb"), eq("kb_version_archive"), anyString(), eq("kb_doc_version"), eq(11L),
                    argThat(detail -> detail.contains("\"vectorPurged\":false"))
            );
        });
    }
}

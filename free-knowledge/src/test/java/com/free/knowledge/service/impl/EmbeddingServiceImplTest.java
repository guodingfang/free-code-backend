package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.free.knowledge.client.embedding.EmbeddingClient;
import com.free.knowledge.client.qdrant.QdrantClient;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.model.dto.EmbeddingRebuildDTO;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.projection.EmbedCandidate;
import com.free.knowledge.model.vo.EmbeddingProbeVO;
import com.free.knowledge.model.vo.EmbeddingRebuildResultVO;
import com.free.knowledge.model.vo.EmbeddingStatusVO;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.support.KnowledgeConstants;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EmbeddingServiceImplTest {

    private final EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    private final QdrantClient qdrantClient = mock(QdrantClient.class);
    private final RqChunkMapper chunkMapper = mock(RqChunkMapper.class);
    private final JobService jobService = mock(JobService.class);
    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final EmbeddingServiceImpl service = new EmbeddingServiceImpl(
            embeddingClient, qdrantClient, properties, chunkMapper, jobService);

    /** LambdaUpdateWrapper 依赖 MP 的 TableInfo 缓存，纯单测环境需要手动初始化 */
    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), RqChunk.class);
    }

    @BeforeEach
    void enableVectorPipeline() {
        properties.getEmbedding().setEnabled(true);
        properties.getEmbedding().setBaseUrl("http://embedding.local/v1");
        properties.getQdrant().setEnabled(true);
        properties.getQdrant().setUrl("http://qdrant.local:6333");
    }

    @Test
    void statusReportsConfigAndCountsWithoutCallingUpstream() {
        properties.getEmbedding().setModel("bge-m3");
        properties.getEmbedding().setDimension(1024);
        when(embeddingClient.isConfigured()).thenReturn(true);
        when(chunkMapper.selectCount(any())).thenReturn(10L, 6L, 2L, 1L, 1L);

        EmbeddingStatusVO vo = service.status();

        assertThat(vo.isEnabled()).isTrue();
        assertThat(vo.isConfigured()).isTrue();
        assertThat(vo.getModel()).isEqualTo("bge-m3");
        assertThat(vo.getDimension()).isEqualTo(1024);
        assertThat(vo.getChunkTotal()).isEqualTo(10);
        assertThat(vo.getEmbedded()).isEqualTo(6);
        assertThat(vo.getPending()).isEqualTo(2);
        assertThat(vo.getFailed()).isEqualTo(1);
        assertThat(vo.getNone()).isEqualTo(1);
    }

    @Test
    void probeWhenNotConfiguredDoesNotCallUpstream() {
        when(embeddingClient.isConfigured()).thenReturn(false);

        EmbeddingProbeVO vo = service.probe();

        assertThat(vo.isAvailable()).isFalse();
        assertThat(vo.isConfigured()).isFalse();
        assertThat(vo.getMessage()).contains("base-url");
    }

    @Test
    void probeSurfacesDimensionMismatch() {
        properties.getEmbedding().setDimension(1024);
        when(embeddingClient.isConfigured()).thenReturn(true);
        when(embeddingClient.embed(anyString())).thenReturn(
                new EmbeddingClient.EmbeddingCallResult(true, List.of(0.1, 0.2), 2, 12, null));

        EmbeddingProbeVO vo = service.probe();

        assertThat(vo.isAvailable()).isTrue();
        assertThat(vo.getDimension()).isEqualTo(2);
        assertThat(vo.getMessage()).contains("维度与配置不一致");
        verify(embeddingClient).embed(anyString());
    }

    @Test
    void probePropagatesSanitizedFailureMessage() {
        when(embeddingClient.isConfigured()).thenReturn(true);
        when(embeddingClient.embed(anyString())).thenReturn(
                new EmbeddingClient.EmbeddingCallResult(false, List.of(), 0, 30, "上游返回错误：401"));

        EmbeddingProbeVO vo = service.probe();

        assertThat(vo.isAvailable()).isFalse();
        assertThat(vo.getDimension()).isNull();
        assertThat(vo.getMessage()).isEqualTo("上游返回错误：401");
    }

    @Test
    void rebuildRejectsWhenEmbeddingNotConfigured() {
        when(embeddingClient.isConfigured()).thenReturn(false);

        assertThatThrownBy(() -> service.rebuild(new EmbeddingRebuildDTO(), 1L, "admin"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("embedding 未启用")
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ResultCode.BUSINESS_ERROR.getCode());
        verifyNoInteractions(jobService);
    }

    @Test
    void rebuildRejectsWhenQdrantNotConfigured() {
        when(embeddingClient.isConfigured()).thenReturn(true);
        properties.getQdrant().setEnabled(false);

        assertThatThrownBy(() -> service.rebuild(new EmbeddingRebuildDTO(), 1L, "admin"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Qdrant 未启用");
        verifyNoInteractions(jobService);
    }

    @Test
    void rebuildRejectsOversizedBatch() {
        properties.getEmbedding().setMaxChunksPerRun(2);
        when(embeddingClient.isConfigured()).thenReturn(true);
        when(qdrantClient.isConfigured()).thenReturn(true);
        when(chunkMapper.selectEmbedCandidates(any(), any(), any(), eq(false), anyString(),
                anyInt(), eq(3))).thenReturn(List.of(candidate(1L), candidate(2L), candidate(3L)));

        assertThatThrownBy(() -> service.rebuild(new EmbeddingRebuildDTO(), 1L, "admin"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("单次最多处理 2 个切块");
        verify(jobService, never()).begin(any(), any(), any(), any(), any(), any());
    }

    @Test
    void rebuildEmbedsBatchAndWritesVectors() {
        properties.getEmbedding().setDimension(2);
        when(embeddingClient.isConfigured()).thenReturn(true);
        when(qdrantClient.isConfigured()).thenReturn(true);
        when(chunkMapper.selectEmbedCandidates(any(), any(), any(), eq(false), anyString(),
                anyInt(), anyInt())).thenReturn(List.of(candidate(11L), candidate(12L)));
        when(jobService.begin(any(), any(), any(), any(), any(), any())).thenReturn(99L);
        when(embeddingClient.embedBatch(anyList())).thenReturn(
                new EmbeddingClient.EmbeddingBatchResult(true,
                        List.of(List.of(0.1, 0.2), List.of(0.3, 0.4)), 2, 20, null));
        when(qdrantClient.ensureCollection(2)).thenReturn(true);
        when(qdrantClient.upsert(anyList())).thenReturn(true);

        EmbeddingRebuildResultVO result = service.rebuild(new EmbeddingRebuildDTO(), 1L, "admin");

        assertThat(result.getJobId()).isEqualTo(99L);
        assertThat(result.getScanned()).isEqualTo(2);
        assertThat(result.getEmbedded()).isEqualTo(2);
        assertThat(result.getFailed()).isZero();
        assertThat(result.getDimension()).isEqualTo(2);
        assertThat(result.getMessage()).isNull();
        verify(jobService).succeed(eq(99L), anyString(), anyLong());
        verify(qdrantClient).upsert(anyList());
    }

    @Test
    void rebuildMarksFailedBatchAndFailsJob() {
        properties.getEmbedding().setDimension(2);
        when(embeddingClient.isConfigured()).thenReturn(true);
        when(qdrantClient.isConfigured()).thenReturn(true);
        when(chunkMapper.selectEmbedCandidates(any(), any(), any(), eq(false), anyString(),
                anyInt(), anyInt())).thenReturn(List.of(candidate(11L)));
        when(jobService.begin(any(), any(), any(), any(), any(), any())).thenReturn(99L);
        when(embeddingClient.embedBatch(anyList())).thenReturn(
                new EmbeddingClient.EmbeddingBatchResult(false, List.of(), 0, 20, "上游返回错误：500"));

        EmbeddingRebuildResultVO result = service.rebuild(new EmbeddingRebuildDTO(), 1L, "admin");

        assertThat(result.getEmbedded()).isZero();
        assertThat(result.getFailed()).isEqualTo(1);
        assertThat(result.getMessage()).contains("上游返回错误：500");
        verify(jobService).fail(eq(99L), anyString(), anyString(), anyLong());
        verify(qdrantClient, never()).upsert(anyList());
    }

    @Test
    void statusExposesAutoScheduleConfig() {
        properties.getEmbedding().getAuto().setInterval(Duration.ofMinutes(5));

        EmbeddingStatusVO vo = service.status();

        assertThat(vo.isAutoEnabled()).isTrue();
        assertThat(vo.getAutoIntervalSeconds()).isEqualTo(300);
        assertThat(vo.getLastAutoRunAt()).isNull();
        assertThat(vo.getLastAutoScanned()).isNull();
    }

    @Test
    void autoRunDoesNothingWhenDisabled() {
        properties.getEmbedding().getAuto().setEnabled(false);

        assertThat(service.autoRun()).isNull();
        verifyNoInteractions(chunkMapper, jobService);
    }

    @Test
    void autoRunSkipsWhenVectorPipelineNotConfigured() {
        when(embeddingClient.isConfigured()).thenReturn(false);

        assertThat(service.autoRun()).isNull();
        verifyNoInteractions(chunkMapper, jobService);
    }

    @Test
    void autoRunSkipsWhenNoCandidate() {
        when(embeddingClient.isConfigured()).thenReturn(true);
        when(qdrantClient.isConfigured()).thenReturn(true);
        when(chunkMapper.selectEmbedCandidates(isNull(), isNull(), isNull(), eq(false),
                anyString(), anyInt(), anyInt())).thenReturn(List.of());

        assertThat(service.autoRun()).isNull();
        verifyNoInteractions(jobService);
    }

    @Test
    void autoRunEmbedsCandidatesWithAutoJobAndExposesLastRun() {
        properties.getEmbedding().setDimension(2);
        properties.getEmbedding().getAuto().setMaxChunksPerRun(10);
        when(embeddingClient.isConfigured()).thenReturn(true);
        when(qdrantClient.isConfigured()).thenReturn(true);
        when(chunkMapper.selectEmbedCandidates(isNull(), isNull(), isNull(), eq(false),
                anyString(), anyInt(), eq(10))).thenReturn(List.of(candidate(11L)));
        when(jobService.begin(any(), any(), any(), any(), any(), any())).thenReturn(99L);
        when(embeddingClient.embedBatch(anyList())).thenReturn(
                new EmbeddingClient.EmbeddingBatchResult(true, List.of(List.of(0.1, 0.2)), 2, 20, null));
        when(qdrantClient.ensureCollection(2)).thenReturn(true);
        when(qdrantClient.upsert(anyList())).thenReturn(true);

        EmbeddingRebuildResultVO result = service.autoRun();

        assertThat(result.getJobId()).isEqualTo(99L);
        assertThat(result.getEmbedded()).isEqualTo(1);
        verify(jobService).begin(eq(KnowledgeConstants.JOB_EMBED), isNull(), isNull(),
                eq("auto"), isNull(), isNull());
        EmbeddingStatusVO status = service.status();
        assertThat(status.getLastAutoRunAt()).isNotNull();
        assertThat(status.getLastAutoScanned()).isEqualTo(1);
        assertThat(status.getLastAutoEmbedded()).isEqualTo(1);
        assertThat(status.getLastAutoFailed()).isZero();
    }

    @Test
    void autoRunRecordsFailureSnapshotForStatus() {
        properties.getEmbedding().setDimension(2);
        when(embeddingClient.isConfigured()).thenReturn(true);
        when(qdrantClient.isConfigured()).thenReturn(true);
        when(chunkMapper.selectEmbedCandidates(isNull(), isNull(), isNull(), eq(false),
                anyString(), anyInt(), anyInt())).thenReturn(List.of(candidate(11L)));
        when(jobService.begin(any(), any(), any(), any(), any(), any())).thenReturn(99L);
        when(embeddingClient.embedBatch(anyList())).thenReturn(
                new EmbeddingClient.EmbeddingBatchResult(false, List.of(), 0, 20, "上游返回错误：500"));

        EmbeddingRebuildResultVO result = service.autoRun();

        assertThat(result.getFailed()).isEqualTo(1);
        EmbeddingStatusVO status = service.status();
        assertThat(status.getLastAutoScanned()).isEqualTo(1);
        assertThat(status.getLastAutoEmbedded()).isZero();
        assertThat(status.getLastAutoFailed()).isEqualTo(1);
        assertThat(status.getLastAutoMessage()).contains("上游返回错误：500");
        verify(jobService).fail(eq(99L), anyString(), anyString(), anyLong());
    }

    private EmbedCandidate candidate(long chunkId) {
        EmbedCandidate candidate = new EmbedCandidate();
        candidate.setChunkId(chunkId);
        candidate.setDocumentId(100L);
        candidate.setVersion(1);
        candidate.setChunkType("requirement");
        candidate.setHeadingPath("一、总体要求");
        candidate.setText("正文");
        candidate.setDocumentTitle("需求文档");
        return candidate;
    }
}

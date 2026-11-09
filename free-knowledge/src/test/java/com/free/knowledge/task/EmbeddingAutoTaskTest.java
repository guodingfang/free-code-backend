package com.free.knowledge.task;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.vo.EmbeddingRebuildResultVO;
import com.free.knowledge.service.EmbeddingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EmbeddingAutoTaskTest {

    private final EmbeddingService embeddingService = mock(EmbeddingService.class);
    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final EmbeddingAutoTask task = new EmbeddingAutoTask(
            embeddingService, properties, redisTemplate);

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void skipsEverythingWhenAutoDisabled() {
        properties.getEmbedding().getAuto().setEnabled(false);

        task.run();

        verifyNoInteractions(embeddingService, redisTemplate);
    }

    @Test
    void skipsWhenAnotherInstanceHoldsTheLease() {
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenReturn(false);

        task.run();

        verifyNoInteractions(embeddingService);
        verify(redisTemplate, never()).execute(any(RedisScript.class), anyList(), any());
    }

    @Test
    void runsAutoRunAndReleasesLeaseWhenAcquired() {
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenReturn(true);
        when(embeddingService.autoRun()).thenReturn(EmbeddingRebuildResultVO.builder()
                .jobId(1L).scanned(2).embedded(2).failed(0).latencyMs(10L).build());

        task.run();

        verify(embeddingService).autoRun();
        verify(redisTemplate).execute(any(RedisScript.class), anyList(), anyString());
    }

    @Test
    void keepsRunningWhenRedisIsUnavailable() {
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new IllegalStateException("redis down"));
        when(embeddingService.autoRun()).thenReturn(null);

        assertThatCode(task::run).doesNotThrowAnyException();

        verify(embeddingService).autoRun();
        verify(redisTemplate, never()).execute(any(RedisScript.class), anyList(), any());
    }

    @Test
    void doesNotFailTheSchedulerWhenAutoRunThrows() {
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenReturn(true);
        when(embeddingService.autoRun()).thenThrow(new IllegalStateException("embedding down"));

        assertThatCode(task::run).doesNotThrowAnyException();

        verify(redisTemplate).execute(any(RedisScript.class), anyList(), any());
    }
}

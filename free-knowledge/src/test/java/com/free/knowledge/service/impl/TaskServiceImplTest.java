package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.mapper.RqTaskMapper;
import com.free.knowledge.model.dto.TaskEnqueueDTO;
import com.free.knowledge.model.entity.RqTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TaskServiceImplTest {

    @Mock private RqTaskMapper taskMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void enqueueReturnsExistingTaskForSameIdempotencyKey() {
        RqTask existing = task(RqTask.STATUS_SUCCEEDED, 1);
        existing.setId(99L);
        when(taskMapper.selectOne(any())).thenReturn(existing);

        TaskServiceImpl service = new TaskServiceImpl(taskMapper, objectMapper);
        TaskEnqueueDTO dto = dto("document_reindex", 10L);

        assertThat(service.enqueue(dto, 1L, "admin").getId()).isEqualTo(99L);
        verify(taskMapper, never()).insert(any());
    }

    @Test
    void enqueueCreatesQueuedTask() {
        when(taskMapper.selectOne(any())).thenReturn(null);
        when(taskMapper.insert(any())).thenAnswer(invocation -> {
            RqTask task = invocation.getArgument(0);
            task.setId(100L);
            return 1;
        });

        TaskServiceImpl service = new TaskServiceImpl(taskMapper, objectMapper);
        var result = service.enqueue(dto("document_reindex", 10L), 1L, "admin");

        assertThat(result.getId()).isEqualTo(100L);
        assertThat(result.getStatus()).isEqualTo(RqTask.STATUS_QUEUED);
        ArgumentCaptor<RqTask> captor = ArgumentCaptor.forClass(RqTask.class);
        verify(taskMapper).insert(captor.capture());
        assertThat(captor.getValue().getMaxAttempts()).isEqualTo(3);
    }

    @Test
    void retryOnlyAllowsFailedOrCancelled() {
        RqTask running = task(RqTask.STATUS_RUNNING, 1);
        when(taskMapper.selectById(1L)).thenReturn(running);
        TaskServiceImpl service = new TaskServiceImpl(taskMapper, objectMapper);

        assertThatThrownBy(() -> service.retry(1L, 1L, "admin"))
                .hasMessageContaining("失败/已取消");
    }

    @Test
    void cancelQueuedTask() {
        RqTask queued = task(RqTask.STATUS_QUEUED, 0);
        when(taskMapper.selectById(1L)).thenReturn(queued);
        TaskServiceImpl service = new TaskServiceImpl(taskMapper, objectMapper);

        assertThat(service.cancel(1L).getStatus()).isEqualTo(RqTask.STATUS_CANCELLED);
        verify(taskMapper).updateById(queued);
    }

    @Test
    void runningCancelIsCooperativeAndWinsBeforeSuccess() {
        RqTask running = task(RqTask.STATUS_RUNNING, 1);
        when(taskMapper.selectById(1L)).thenReturn(running);
        TaskServiceImpl service = new TaskServiceImpl(taskMapper, objectMapper);

        var cancelled = service.cancel(1L);
        assertThat(cancelled.getStatus()).isEqualTo(RqTask.STATUS_RUNNING);
        assertThat(cancelled.getCancelRequested()).isTrue();

        service.markSucceeded(1L);
        assertThat(running.getStatus()).isEqualTo(RqTask.STATUS_CANCELLED);
    }

    @Test
    void progressIsClamped() {
        RqTask running = task(RqTask.STATUS_RUNNING, 1);
        when(taskMapper.selectById(1L)).thenReturn(running);
        TaskServiceImpl service = new TaskServiceImpl(taskMapper, objectMapper);

        service.updateProgress(1L, 150, "embedding");

        assertThat(running.getProgress()).isEqualTo(100);
        assertThat(running.getStage()).isEqualTo("embedding");
    }

    @Test
    void failedTaskIsRequeuedUntilMaxAttempts() {
        RqTask first = task(RqTask.STATUS_RUNNING, 1);
        RqTask last = task(RqTask.STATUS_RUNNING, 3);
        when(taskMapper.selectById(1L)).thenReturn(first);
        when(taskMapper.selectById(2L)).thenReturn(last);
        TaskServiceImpl service = new TaskServiceImpl(taskMapper, objectMapper);

        service.markFailed(1L, "boom");
        assertThat(first.getStatus()).isEqualTo(RqTask.STATUS_QUEUED);
        assertThat(first.getLastError()).isEqualTo("boom");

        service.markFailed(2L, "boom");
        assertThat(last.getStatus()).isEqualTo(RqTask.STATUS_FAILED);
    }

    @Test
    void claimMarksRunningAndIncrementsAttempts() {
        RqTask queued = task(RqTask.STATUS_QUEUED, 1);
        when(taskMapper.claimOne(any())).thenReturn(queued);
        TaskServiceImpl service = new TaskServiceImpl(taskMapper, objectMapper);

        RqTask claimed = service.claim("worker-1", Duration.ofSeconds(60));

        assertThat(claimed.getStatus()).isEqualTo(RqTask.STATUS_RUNNING);
        assertThat(claimed.getAttempts()).isEqualTo(2);
        assertThat(claimed.getLeaseOwner()).isEqualTo("worker-1");
        assertThat(claimed.getLeaseUntil()).isAfter(LocalDateTime.now());
    }

    private TaskEnqueueDTO dto(String type, Long bizId) {
        TaskEnqueueDTO dto = new TaskEnqueueDTO();
        dto.setTaskType(type);
        dto.setBizId(bizId);
        dto.setPayload(objectMapper.createObjectNode());
        return dto;
    }

    private RqTask task(String status, int attempts) {
        RqTask task = new RqTask();
        task.setId(1L);
        task.setTaskType("document_reindex");
        task.setBizId(10L);
        task.setStatus(status);
        task.setAttempts(attempts);
        task.setMaxAttempts(3);
        task.setNextRunAt(LocalDateTime.now().minusSeconds(1));
        return task;
    }
}

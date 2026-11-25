package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.mapper.RqTaskMapper;
import com.free.knowledge.model.dto.TaskEnqueueDTO;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.model.vo.TaskVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TaskServiceImplTest {

    @Mock private RqTaskMapper taskMapper;
    @Mock private RqDocumentMapper documentMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private TaskServiceImpl service() {
        return new TaskServiceImpl(taskMapper, documentMapper, objectMapper);
    }

    @Test
    void enqueueReturnsExistingTaskForSameIdempotencyKey() {
        RqTask existing = task(RqTask.STATUS_SUCCEEDED, 1);
        existing.setId(99L);
        when(documentMapper.selectById(10L)).thenReturn(new RqDocument());
        when(taskMapper.selectOne(any())).thenReturn(existing);

        TaskVO result = service().enqueue(dto("document_reindex", 10L), 1L, "admin");

        assertThat(result.getId()).isEqualTo(99L);
        // 命中幂等键要显式告知，前端才不会傻等一条早就 succeeded 的任务
        assertThat(result.getDeduplicated()).isTrue();
        assertThat(result.getStatus()).isEqualTo(RqTask.STATUS_SUCCEEDED);
        verify(taskMapper, never()).insert(any());
    }

    @Test
    void enqueueRejectsMissingDocumentTarget() {
        when(documentMapper.selectById(404L)).thenReturn(null);

        assertThatThrownBy(() -> service().enqueue(dto("document_reindex", 404L), 1L, "admin"))
                .hasMessageContaining("文档不存在");
        verify(taskMapper, never()).insert(any());
    }

    @Test
    void enqueueCreatesQueuedTask() {
        when(documentMapper.selectById(10L)).thenReturn(new RqDocument());
        when(taskMapper.selectOne(any())).thenReturn(null);
        when(taskMapper.insert(any())).thenAnswer(invocation -> {
            RqTask task = invocation.getArgument(0);
            task.setId(100L);
            return 1;
        });

        var result = service().enqueue(dto("document_reindex", 10L), 1L, "admin");

        assertThat(result.getId()).isEqualTo(100L);
        assertThat(result.getStatus()).isEqualTo(RqTask.STATUS_QUEUED);
        assertThat(result.getDeduplicated()).isNull();
        ArgumentCaptor<RqTask> captor = ArgumentCaptor.forClass(RqTask.class);
        verify(taskMapper).insert(captor.capture());
        assertThat(captor.getValue().getMaxAttempts()).isEqualTo(3);
    }

    @Test
    void cleanupUsesSeparateWindowsForFinishedAndFailed() {
        when(taskMapper.delete(any())).thenReturn(2);

        int deleted = service().cleanupFinished(7);

        assertThat(deleted).isEqualTo(4);
        // 两次 delete：succeeded/cancelled 走入参天数，failed 走独立的更长保留期
        verify(taskMapper, times(2)).delete(any());
    }

    @Test
    void retryOnlyAllowsFailedOrCancelled() {
        RqTask running = task(RqTask.STATUS_RUNNING, 1);
        when(taskMapper.selectById(1L)).thenReturn(running);

        assertThatThrownBy(() -> service().retry(1L, 1L, "admin"))
                .hasMessageContaining("失败/已取消");
    }

    @Test
    void cancelQueuedTask() {
        RqTask queued = task(RqTask.STATUS_QUEUED, 0);
        when(taskMapper.selectById(1L)).thenReturn(queued);

        assertThat(service().cancel(1L).getStatus()).isEqualTo(RqTask.STATUS_CANCELLED);
        verify(taskMapper).updateById(queued);
    }

    @Test
    void runningCancelIsCooperativeAndWinsBeforeSuccess() {
        RqTask running = task(RqTask.STATUS_RUNNING, 1);
        when(taskMapper.selectById(1L)).thenReturn(running);
        TaskServiceImpl service = service();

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

        service().updateProgress(1L, 150, "embedding");

        assertThat(running.getProgress()).isEqualTo(100);
        assertThat(running.getStage()).isEqualTo("embedding");
    }

    @Test
    void failedTaskIsRequeuedUntilMaxAttempts() {
        RqTask first = task(RqTask.STATUS_RUNNING, 1);
        RqTask last = task(RqTask.STATUS_RUNNING, 3);
        when(taskMapper.selectById(1L)).thenReturn(first);
        when(taskMapper.selectById(2L)).thenReturn(last);
        TaskServiceImpl service = service();

        service.markFailed(1L, "boom");
        assertThat(first.getStatus()).isEqualTo(RqTask.STATUS_QUEUED);
        assertThat(first.getLastError()).isEqualTo("boom");

        service.markFailed(2L, "boom");
        assertThat(last.getStatus()).isEqualTo(RqTask.STATUS_FAILED);
    }

    @Test
    void markSucceededClearsStaleErrorFromPreviousAttempt() {
        RqTask retried = task(RqTask.STATUS_RUNNING, 2);
        retried.setLastError("embedding 未启用或未配置 base-url");
        when(taskMapper.selectById(1L)).thenReturn(retried);

        service().markSucceeded(1L);

        assertThat(retried.getStatus()).isEqualTo(RqTask.STATUS_SUCCEEDED);
        assertThat(retried.getLastError()).isNull();
        // updateById 会跳过 null 字段，必须再发一条显式 set null 的 update
        verify(taskMapper, times(1)).update(any(), any());
    }

    @Test
    void claimMarksRunningAndIncrementsAttempts() {
        RqTask queued = task(RqTask.STATUS_QUEUED, 1);
        when(taskMapper.claimOne(any())).thenReturn(queued);

        RqTask claimed = service().claim("worker-1", Duration.ofSeconds(60));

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

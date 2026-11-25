package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.mapper.RqTaskMapper;
import com.free.knowledge.model.dto.TaskEnqueueDTO;
import com.free.knowledge.model.dto.TaskListDTO;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.model.vo.TaskVO;
import com.free.knowledge.model.vo.TaskStatsVO;
import com.free.knowledge.service.TaskService;
import com.free.knowledge.service.support.TaskTypes;
import com.free.knowledge.util.HashUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class TaskServiceImpl implements TaskService {

    /** 目标在 free-knowledge 自己的库里，入队前可以廉价校验 —— 避免排进一个必然失败的任务 */
    private static final Set<String> DOCUMENT_TARGET_TYPES = Set.of(
            TaskTypes.DOCUMENT_REINDEX, TaskTypes.EMBEDDING_REBUILD);

    private final RqTaskMapper taskMapper;
    private final RqDocumentMapper documentMapper;
    private final ObjectMapper objectMapper;

    /** 失败任务保留更久：它是唯一的失败证据，清掉就再也查不到原因了 */
    @Value("${knowledge.task.failed-retention-days:90}")
    private int failedRetentionDays;

    @Override
    @Transactional
    public TaskVO enqueue(TaskEnqueueDTO dto, Long userId, String username) {
        String type = dto.getTaskType() == null ? "" : dto.getTaskType().trim();
        if (!TaskTypes.ALL.contains(type)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的任务类型: " + type);
        }
        if (dto.getBizId() == null && !TaskTypes.DOCUMENT_IMPORT.equals(type)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "bizId 不能为空");
        }
        requireTargetExists(type, dto.getBizId());
        String payloadJson = dto.getPayload() == null ? null : dto.getPayload().toString();
        String key = dto.getIdempotencyKey();
        if (key == null || key.isBlank()) {
            key = type + ":" + dto.getBizId() + ":" + HashUtils.sha256(payloadJson == null ? "" : payloadJson);        }
        RqTask existing = taskMapper.selectOne(new LambdaQueryWrapper<RqTask>()
                .eq(RqTask::getIdempotencyKey, key));
        if (existing != null) {
            return deduplicated(existing);
        }
        RqTask task = new RqTask();
        task.setTaskType(type);
        task.setBizId(dto.getBizId());
        task.setModuleId(dto.getModuleId());
        task.setPayloadJson(payloadJson);
        task.setStatus(RqTask.STATUS_QUEUED);
        task.setPriority(dto.getPriority() == null ? 0 : dto.getPriority());
        task.setAttempts(0);
        task.setMaxAttempts(dto.getMaxAttempts() == null ? 3 : Math.max(1, dto.getMaxAttempts()));
        task.setProgress(0);
        task.setCancelRequested(0);
        task.setNextRunAt(LocalDateTime.now());
        task.setIdempotencyKey(key);
        task.setCreatedBy(userId);
        task.setOperator(username);
        try {
            taskMapper.insert(task);
        } catch (DuplicateKeyException duplicate) {
            // 并发提交同一幂等键：唯一索引兜底，返回已存在任务
            RqTask raced = taskMapper.selectOne(new LambdaQueryWrapper<RqTask>()
                    .eq(RqTask::getIdempotencyKey, key));
            if (raced != null) {
                return deduplicated(raced);
            }
            throw duplicate;
        }
        return toVO(task);
    }

    @Override
    public PageResult<TaskVO> list(TaskListDTO dto) {
        int pageNo = dto.getPage() == null || dto.getPage() < 1 ? 1 : dto.getPage();
        int pageSize = dto.getPageSize() == null ? 20 : Math.min(Math.max(dto.getPageSize(), 1), 100);
        LambdaQueryWrapper<RqTask> wrapper = new LambdaQueryWrapper<RqTask>()
                .eq(dto.getTaskType() != null && !dto.getTaskType().isBlank(),
                        RqTask::getTaskType, dto.getTaskType())
                .eq(dto.getStatus() != null && !dto.getStatus().isBlank(),
                        RqTask::getStatus, dto.getStatus())
                .eq(dto.getBizId() != null, RqTask::getBizId, dto.getBizId())
                .orderByDesc(RqTask::getCreatedAt);
        Page<RqTask> result = taskMapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
        List<TaskVO> list = result.getRecords().stream().map(this::toVO).toList();
        return PageResult.of(list, result.getTotal());
    }

    @Override
    public TaskVO detail(Long id) {
        return toVO(require(id));
    }

    @Override
    @Transactional
    public TaskVO retry(Long id, Long userId, String username) {
        RqTask task = require(id);
        if (!RqTask.STATUS_FAILED.equals(task.getStatus())
                && !RqTask.STATUS_CANCELLED.equals(task.getStatus())) {
            throw new BusinessException(ResultCode.CONFLICT, "只有失败/已取消任务可以重试");
        }
        task.setStatus(RqTask.STATUS_QUEUED);
        task.setNextRunAt(LocalDateTime.now());
        task.setAttempts(0);
        task.setLeaseOwner(null);
        task.setLeaseUntil(null);
        task.setLastError(null);
        task.setFinishedAt(null);
        task.setCreatedBy(userId);
        task.setOperator(username);
        taskMapper.updateById(task);
        return toVO(task);
    }

    @Override
    @Transactional
    public TaskVO cancel(Long id) {
        RqTask task = require(id);
        if (RqTask.STATUS_RUNNING.equals(task.getStatus())) {
            task.setCancelRequested(1);
            taskMapper.updateById(task);
            return toVO(task);
        }
        if (!RqTask.STATUS_QUEUED.equals(task.getStatus())) {
            throw new BusinessException(ResultCode.CONFLICT, "只有排队中/运行中的任务可以取消");
        }
        task.setStatus(RqTask.STATUS_CANCELLED);
        task.setFinishedAt(LocalDateTime.now());
        taskMapper.updateById(task);
        return toVO(task);
    }

    @Override
    @Transactional
    public RqTask claim(String owner, Duration lease) {
        LocalDateTime now = LocalDateTime.now();
        taskMapper.recoverExpired(now);
        RqTask task = taskMapper.claimOne(now);
        if (task == null) {
            return null;
        }
        task.setStatus(RqTask.STATUS_RUNNING);
        task.setStage("running");
        task.setProgress(1);
        task.setAttempts((task.getAttempts() == null ? 0 : task.getAttempts()) + 1);
        task.setLeaseOwner(owner);
        task.setLeaseUntil(now.plus(lease));
        taskMapper.updateById(task);
        return task;
    }

    @Override
    public void markSucceeded(Long id) {
        RqTask task = require(id);
        if (Integer.valueOf(1).equals(task.getCancelRequested())) {
            markCancelled(id);
            return;
        }
        task.setStatus(RqTask.STATUS_SUCCEEDED);
        task.setProgress(100);
        task.setStage("done");
        task.setLeaseOwner(null);
        task.setLeaseUntil(null);
        task.setFinishedAt(LocalDateTime.now());
        boolean hadError = task.getLastError() != null;
        task.setLastError(null);
        taskMapper.updateById(task);
        if (hadError) {
            // updateById 会跳过 null 字段：重试成功的那条任务不能还挂着上次失败的红字。
            // 用字符串列名而不是 lambda：这条 null-set 不需要 lambda 缓存，单测里也能跑。
            taskMapper.update(null, Wrappers.<RqTask>update()
                    .eq("id", id)
                    .set("last_error", null));
        }
    }

    @Override
    public void markCancelled(Long id) {
        RqTask task = require(id);
        task.setStatus(RqTask.STATUS_CANCELLED);
        task.setStage("cancelled");
        task.setLeaseOwner(null);
        task.setLeaseUntil(null);
        task.setFinishedAt(LocalDateTime.now());
        taskMapper.updateById(task);
    }

    @Override
    public void updateProgress(Long id, int progress, String stage) {
        RqTask task = require(id);
        task.setProgress(Math.min(100, Math.max(0, progress)));
        task.setStage(stage);
        taskMapper.updateById(task);
    }

    @Override
    public TaskStatsVO stats() {
        LocalDateTime now = LocalDateTime.now();
        RqTask oldest = taskMapper.selectOne(new LambdaQueryWrapper<RqTask>()
                .eq(RqTask::getStatus, RqTask.STATUS_QUEUED)
                .orderByAsc(RqTask::getNextRunAt)
                .last("LIMIT 1"));
        long succeeded24h = countSince(RqTask.STATUS_SUCCEEDED, now.minusHours(24));
        long failed24h = countSince(RqTask.STATUS_FAILED, now.minusHours(24));
        long finished = succeeded24h + failed24h;
        return TaskStatsVO.builder()
                .total(taskMapper.selectCount(null))
                .queued(count(RqTask.STATUS_QUEUED))
                .running(count(RqTask.STATUS_RUNNING))
                .succeeded(count(RqTask.STATUS_SUCCEEDED))
                .failed(count(RqTask.STATUS_FAILED))
                .cancelled(count(RqTask.STATUS_CANCELLED))
                .oldestQueuedAt(oldest == null ? null : oldest.getNextRunAt())
                .oldestQueuedWaitSeconds(oldest == null ? 0
                        : Math.max(0, java.time.Duration.between(oldest.getNextRunAt(), now).getSeconds()))
                .succeeded24h(succeeded24h)
                .failed24h(failed24h)
                .failureRate24h(finished == 0 ? 0 : failed24h * 100.0 / finished)
                .build();
    }

    @Override
    public int cleanupFinished(int days) {
        // 物理删除不可恢复：下限 1 天，避免「刚跑完就被清掉」；上限 365 天，避免误传大数
        int keepDays = Math.min(Math.max(1, days), 365);
        LocalDateTime now = LocalDateTime.now();
        int deleted = taskMapper.delete(new LambdaQueryWrapper<RqTask>()
                .in(RqTask::getStatus, RqTask.STATUS_SUCCEEDED, RqTask.STATUS_CANCELLED)
                .isNotNull(RqTask::getFinishedAt)
                .lt(RqTask::getFinishedAt, now.minusDays(keepDays)));
        // failed 是唯一的失败证据：按独立（更长）的保留期清理，不跟着 succeeded 一起删
        int failedDays = Math.min(Math.max(keepDays, failedRetentionDays), 3650);
        deleted += taskMapper.delete(new LambdaQueryWrapper<RqTask>()
                .eq(RqTask::getStatus, RqTask.STATUS_FAILED)
                .isNotNull(RqTask::getFinishedAt)
                .lt(RqTask::getFinishedAt, now.minusDays(failedDays)));
        return deleted;
    }

    /** 入队前校验目标存在：只有目标在 free-knowledge 自己库里的类型才校验 */
    private void requireTargetExists(String type, Long bizId) {
        if (bizId == null || !DOCUMENT_TARGET_TYPES.contains(type)) {
            return;
        }
        // @TableLogic 会过滤已软删的文档，所以「已删除」同样判为不存在
        if (documentMapper.selectById(bizId) == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "文档不存在: " + bizId);
        }
    }

    private long count(String status) {
        return taskMapper.selectCount(new LambdaQueryWrapper<RqTask>()
                .eq(RqTask::getStatus, status));
    }

    private long countSince(String status, LocalDateTime since) {
        return taskMapper.selectCount(new LambdaQueryWrapper<RqTask>()
                .eq(RqTask::getStatus, status)
                .ge(RqTask::getFinishedAt, since));
    }

    @Override
    public void markFailed(Long id, String error) {
        RqTask task = require(id);
        String message = error == null ? "unknown error" : error;
        task.setLastError(message.length() > 500 ? message.substring(0, 500) : message);
        task.setLeaseOwner(null);
        task.setLeaseUntil(null);
        int attempts = task.getAttempts() == null ? 1 : task.getAttempts();
        int max = task.getMaxAttempts() == null ? 3 : task.getMaxAttempts();
        if (attempts < max) {
            task.setStatus(RqTask.STATUS_QUEUED);
            task.setNextRunAt(LocalDateTime.now().plusSeconds(Math.min(300L, 10L * attempts)));
        } else {
            task.setStatus(RqTask.STATUS_FAILED);
            task.setFinishedAt(LocalDateTime.now());
        }
        taskMapper.updateById(task);
    }

    private RqTask require(Long id) {
        RqTask task = taskMapper.selectById(id);
        if (task == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "任务不存在: " + id);
        }
        return task;
    }

    /** 命中幂等键：明确告诉调用方「没新建，这是已有那条」，别傻等它变 running */
    private TaskVO deduplicated(RqTask existing) {
        TaskVO vo = toVO(existing);
        vo.setDeduplicated(true);
        return vo;
    }

    private TaskVO toVO(RqTask task) {
        TaskVO vo = new TaskVO();
        vo.setId(task.getId());
        vo.setTaskType(task.getTaskType());
        vo.setBizId(task.getBizId());
        vo.setModuleId(task.getModuleId());
        vo.setStatus(task.getStatus());
        vo.setPriority(task.getPriority());
        vo.setAttempts(task.getAttempts());
        vo.setMaxAttempts(task.getMaxAttempts());
        vo.setProgress(task.getProgress());
        vo.setStage(task.getStage());
        vo.setCancelRequested(Integer.valueOf(1).equals(task.getCancelRequested()));
        vo.setNextRunAt(task.getNextRunAt());
        vo.setLastError(task.getLastError());
        vo.setCreatedBy(task.getCreatedBy());
        vo.setOperator(task.getOperator());
        vo.setCreatedAt(task.getCreatedAt());
        vo.setUpdatedAt(task.getUpdatedAt());
        vo.setFinishedAt(task.getFinishedAt());
        if (task.getPayloadJson() != null && !task.getPayloadJson().isBlank()) {
            try {
                JsonNode payload = objectMapper.readTree(task.getPayloadJson());
                vo.setPayload(payload);
            } catch (Exception ignored) {
                // 非法历史 payload 不阻塞列表
            }
        }
        return vo;
    }
}

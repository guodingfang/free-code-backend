package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.knowledge.mapper.RqJobMapper;
import com.free.knowledge.model.dto.JobListDTO;
import com.free.knowledge.model.entity.RqJob;
import com.free.knowledge.model.vo.JobVO;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/**
 * 任务记录实现。
 * <p>
 * 独立事务（REQUIRES_NEW）：业务事务回滚时任务失败记录仍能保留；
 * 任务表自身异常只记日志，绝不影响导入 / 重建主流程。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobServiceImpl implements JobService {

    private final RqJobMapper jobMapper;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long begin(String jobType, Long bizId, Long userId, String username, Long moduleId, Long pageId) {
        try {
            RqJob job = new RqJob();
            job.setJobType(jobType);
            job.setBizId(bizId);
            job.setStatus(KnowledgeConstants.JOB_RUNNING);
            job.setUserId(userId);
            job.setUsername(username);
            job.setModuleId(moduleId);
            job.setPageId(pageId);
            job.setAttempts(1);
            job.setTokenIn(0);
            job.setTokenOut(0);
            job.setStartedAt(LocalDateTime.now());
            jobMapper.insert(job);
            return job.getId();
        } catch (Exception e) {
            log.warn("创建知识任务失败: type={}, bizId={}", jobType, bizId, e);
            return null;
        }
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void succeed(Long jobId, String stage, long latencyMs) {
        finish(jobId, KnowledgeConstants.JOB_SUCCEEDED, stage, null, null, latencyMs);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(Long jobId, String errorCode, String errorMessage, long latencyMs) {
        finish(jobId, KnowledgeConstants.JOB_FAILED, null, errorCode, errorMessage, latencyMs);
    }

    @Override
    public PageResult<JobVO> list(JobListDTO dto) {
        int pageNo = dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = dto.getPageSize() != null ? Math.min(Math.max(dto.getPageSize(), 1), 100) : 10;
        String jobType = trimToNull(dto.getJobType());
        String status = trimToNull(dto.getStatus());
        jobType = jobType == null ? null : jobType.toLowerCase(Locale.ROOT);
        status = status == null ? null : status.toLowerCase(Locale.ROOT);

        LambdaQueryWrapper<RqJob> wrapper = new LambdaQueryWrapper<RqJob>()
                .eq(jobType != null, RqJob::getJobType, jobType)
                .eq(status != null, RqJob::getStatus, status)
                .eq(dto.getBizId() != null, RqJob::getBizId, dto.getBizId())
                .eq(dto.getModuleId() != null, RqJob::getModuleId, dto.getModuleId())
                .eq(dto.getPageId() != null, RqJob::getPageId, dto.getPageId())
                .eq(dto.getUserId() != null, RqJob::getUserId, dto.getUserId())
                .orderByDesc(RqJob::getCreatedAt)
                .orderByDesc(RqJob::getId);

        Page<RqJob> result = jobMapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
        List<JobVO> list = result.getRecords().stream().map(this::toVO).toList();
        return PageResult.of(list, result.getTotal());
    }

    @Override
    public JobVO detail(Long id) {
        RqJob job = id == null ? null : jobMapper.selectById(id);
        if (job == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "任务不存在");
        }
        return toVO(job);
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private JobVO toVO(RqJob job) {
        JobVO vo = new JobVO();
        vo.setId(job.getId());
        vo.setJobType(job.getJobType());
        vo.setBizId(job.getBizId());
        vo.setStatus(job.getStatus());
        vo.setStage(job.getStage());
        vo.setUserId(job.getUserId());
        vo.setUsername(job.getUsername());
        vo.setModuleId(job.getModuleId());
        vo.setPageId(job.getPageId());
        vo.setInputRef(job.getInputRef());
        vo.setOutputRef(job.getOutputRef());
        vo.setErrorCode(job.getErrorCode());
        vo.setErrorMessage(job.getErrorMessage());
        vo.setAttempts(job.getAttempts());
        vo.setTokenIn(job.getTokenIn());
        vo.setTokenOut(job.getTokenOut());
        vo.setLatencyMs(job.getLatencyMs());
        vo.setStartedAt(job.getStartedAt());
        vo.setFinishedAt(job.getFinishedAt());
        vo.setCreatedAt(job.getCreatedAt());
        return vo;
    }

    private void finish(Long jobId, String status, String stage, String errorCode,
                        String errorMessage, long latencyMs) {
        if (jobId == null) {
            return;
        }
        try {
            jobMapper.update(null, new LambdaUpdateWrapper<RqJob>()
                    .eq(RqJob::getId, jobId)
                    .set(RqJob::getStatus, status)
                    .set(stage != null, RqJob::getStage, stage)
                    .set(RqJob::getErrorCode, errorCode)
                    .set(RqJob::getErrorMessage, errorMessage)
                    .set(RqJob::getLatencyMs, latencyMs)
                    .set(RqJob::getFinishedAt, LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("更新知识任务失败: jobId={}, status={}", jobId, status, e);
        }
    }
}

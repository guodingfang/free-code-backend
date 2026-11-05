package com.free.knowledge.service;

import com.free.common.core.PageResult;
import com.free.knowledge.model.dto.JobListDTO;
import com.free.knowledge.model.vo.JobVO;

/**
 * 知识域任务记录。P0 同步执行，但统一落 rq_job，接口与 P1 异步任务保持一致。
 */
public interface JobService {

    /** 开始任务，返回任务 ID；记录失败时返回 null，不阻塞业务 */
    Long begin(String jobType, Long bizId, Long userId, String username, Long moduleId, Long pageId);

    void succeed(Long jobId, String stage, long latencyMs);

    void fail(Long jobId, String errorCode, String errorMessage, long latencyMs);

    /** 任务列表，按创建时间倒序 */
    PageResult<JobVO> list(JobListDTO dto);

    /** 任务详情；不存在返回 1100 */
    JobVO detail(Long id);
}

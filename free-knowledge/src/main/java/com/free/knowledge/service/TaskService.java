package com.free.knowledge.service;

import com.free.common.core.PageResult;
import com.free.knowledge.model.dto.TaskEnqueueDTO;
import com.free.knowledge.model.dto.TaskListDTO;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.model.vo.TaskVO;
import com.free.knowledge.model.vo.TaskStatsVO;

import java.time.Duration;

public interface TaskService {

    TaskVO enqueue(TaskEnqueueDTO dto, Long userId, String username);

    PageResult<TaskVO> list(TaskListDTO dto);

    TaskVO detail(Long id);

    TaskVO retry(Long id, Long userId, String username);

    TaskVO cancel(Long id);

    /**
     * Worker 抢占一条任务；返回 null 表示当前没有可执行任务。
     */
    RqTask claim(String owner, Duration lease);

    void markSucceeded(Long id);

    void markFailed(Long id, String error);

    void markCancelled(Long id);

    void updateProgress(Long id, int progress, String stage);

    TaskStatsVO stats();

    /**
     * 删除已完成/已取消任务；days 为保留天数，最小 1。
     */
    int cleanupFinished(int days);
}

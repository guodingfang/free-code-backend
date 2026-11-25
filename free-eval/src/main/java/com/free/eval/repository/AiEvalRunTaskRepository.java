package com.free.eval.repository;

import com.free.eval.model.document.AiEvalRunTask;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface AiEvalRunTaskRepository extends MongoRepository<AiEvalRunTask, String> {

    Optional<AiEvalRunTask> findByTaskId(String taskId);

    List<AiEvalRunTask> findByStatusOrderByCreatedAtAsc(String status);

    /** 用于「同一时刻只允许一个运行中任务」的互斥判定 */
    List<AiEvalRunTask> findByStatusIn(List<String> statuses);

    List<AiEvalRunTask> findTop20ByOrderByCreatedAtDesc();

    /** 幂等判定：同参数在窗口内重复提交时复用已有任务 */
    List<AiEvalRunTask> findByCreatedAtAfterAndStatusIn(LocalDateTime after, List<String> statuses);
}

package com.free.ai.service;

import com.free.ai.model.dto.EvalRunPublishDTO;

import java.util.List;
import java.util.Map;

/**
 * 评测漂移看板只读接口。
 * <p>
 * 数据来源有两处：Mongo {@code ai_eval_runs}（发布进来的，jar/容器部署也能读）
 * 与磁盘 {@code ai.eval.live-root}（历史 run 与本地开发）。读取时合并、按 runId 去重，Mongo 优先。
 */
public interface EvalDriftService {

    List<Map<String, Object>> runs(int limit);

    Map<String, Object> latest();

    Map<String, Object> run(String runId);

    Map<String, Object> detail(String runId, String caseId);

    List<Map<String, Object>> trend(int limit);

    /**
     * 看板自身的数据源状态：Mongo 与磁盘各有几条、能不能读、为什么是空的。
     * 让前端空状态能说清原因，而不是只有「暂无数据」。
     */
    Map<String, Object> status();

    /**
     * 发布一次 run（幂等：同 runId 覆盖），返回入库后的 run 摘要。
     */
    Map<String, Object> publish(EvalRunPublishDTO dto, Long userId, String username);
}

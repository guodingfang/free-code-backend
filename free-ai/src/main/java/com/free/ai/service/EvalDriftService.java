package com.free.ai.service;

import java.util.List;
import java.util.Map;

/**
 * 评测漂移看板只读接口。
 */
public interface EvalDriftService {

    List<Map<String, Object>> runs(int limit);

    Map<String, Object> latest();

    Map<String, Object> run(String runId);

    Map<String, Object> detail(String runId, String caseId);

    List<Map<String, Object>> trend(int limit);
}

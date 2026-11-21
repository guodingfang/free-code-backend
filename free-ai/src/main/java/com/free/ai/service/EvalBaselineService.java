package com.free.ai.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * 评测结构基线（每个用例的 PageSchema 快照）的存取。
 * <p>
 * 供评测脚本做漂移比对：脚本跑完先从库里取上一次的基线，比完再把本次存为新基线。
 * 这样基线不再依赖磁盘目录，部署机不挂卷也能比对。
 */
public interface EvalBaselineService {

    /**
     * 保存一次 run 的结构快照（按 runId 覆盖）。
     *
     * @param schemas {caseId: PageSchema}
     */
    Map<String, Object> save(String runId, String caseSetVersion, String generatedAt,
                             JsonNode schemas, String username);

    /**
     * 取最近一次基线（可排除某个 runId，便于"排除自己当基线"）。
     *
     * @return {runId, caseSetVersion, generatedAt, caseCount, schemas}；没有则 null
     */
    Map<String, Object> latest(String excludeRunId);

    /** 基线列表（不含 schemas，避免响应过大） */
    List<Map<String, Object>> versions();

    /** 指定 runId 的基线（含 schemas） */
    Map<String, Object> byRunId(String runId);
}

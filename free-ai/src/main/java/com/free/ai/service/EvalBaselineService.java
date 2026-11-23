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
     * <p>
     * 用这个重载不校验全集 —— 只在调用方明确知道自己在做什么时用
     * （例如运维手工重建基线）。正常评测流程请用下面带 {@code expectedCaseCount} 的重载。
     *
     * @param schemas {caseId: PageSchema}
     */
    default Map<String, Object> save(String runId, String caseSetVersion, String generatedAt,
                                     JsonNode schemas, String username) {
        return save(runId, caseSetVersion, generatedAt, schemas, null, true, username);
    }

    /**
     * 保存一次 run 的结构快照，并校验「这次跑的是不是全集」。
     * <p>
     * 为什么要在服务端拦：基线是**整集**的结构参照。用 {@code --only=P2-G09} 只跑一条就把它
     * 覆盖成 1 条，后面跑全量时其余 10 条在基线里找不到对照，漂移会**静默跳过** ——
     * 这种坏数据不会报错，只会让结论变得没意义。拦在服务端，任何调用方（脚本 / curl /
     * 以后的前端）都绕不过去。
     *
     * @param expectedCaseCount 本次运行的**用例数**（不是成功数）。null 表示不校验
     * @param allowPartial      显式允许保存子集基线（调试用）
     */
    Map<String, Object> save(String runId, String caseSetVersion, String generatedAt,
                             JsonNode schemas, Integer expectedCaseCount, boolean allowPartial,
                             String username);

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

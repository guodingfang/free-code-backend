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
     * 保存一次 run 的结构快照。
     * <p>
     * <b>子集运行会自动合并</b>：{@code expectedCaseCount} 小于生效用例集条数时，
     * 本次产出的那几条按 caseId 覆盖到上一份基线上，其余用例的参照原样保留。
     * 这样用 {@code --only=P2-G09} 调试不会再把 11 条基线打成 1 条。
     * <p>
     * 早期做法是「子集直接拒绝保存」。拒绝能防住误用，但没解决"调试跑本身合法"这件事，
     * 而且已经被污染的历史数据仍然留在库里 —— 合并才是正解。
     *
     * @param expectedCaseCount 本次运行的**用例数**（不是成功数）。null 表示不判断，按全量处理
     * @param allowPartial      已废弃：合并策略下不再需要"允许子集"这个开关，保留参数仅为兼容既有调用方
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

package com.free.ai.client.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.support.AiJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 只读调用 free-eval 的评测数据（总览页需要）。
 * <p>
 * 为什么走 HTTP 而不是读库：评测数据在**独立库 `free_eval`** 里，属于 free-eval 的域。
 * free-ai 直接连那个库会破坏「各服务不共享表」的边界，也会让两边的数据模型互相绑死。
 * 这里只调三个稳定的只读端点，且**全部 fail-open**：
 * 总览是聚合视图，评测服务短暂不可用时那一格显示「取不到」，不能让整屏变白。
 * <p>
 * ⚠️ 历史上 free-ai 里还留着一份 EvalCaseService / EvalRunTaskService 实现 ——
 * 它们读的是 `free_ai` 库，而数据已迁到 `free_eval`，读出来永远是空的。
 * 那种「代码在、数据不在」比报错更糟：界面显示 0 条用例，看起来像题库空了。
 * 所以这里把评测侧数据全部改为远程读取，free-ai 内不再保留任何评测集合的副本。
 */
@Slf4j
@Component
public class EvalRemoteClient {

    private final RestTemplate restTemplate;
    private final AiJson aiJson;

    public EvalRemoteClient(
            @Qualifier("evalRemoteRestTemplate") RestTemplate restTemplate,
            AiJson aiJson) {
        this.restTemplate = restTemplate;
        this.aiJson = aiJson;
    }

    /**
     * 最近一次评测回归（`/api/ai/eval/regression/latest`）。
     *
     * @return 失败或不可用时返回 null（调用方据此显示「取不到」，而不是 0）
     */
    public JsonNode regressionLatest() {
        return get("/api/ai/eval/regression/latest?limit=20");
    }

    /** 最近任务（`/api/ai/eval/runs/list`），供总览显示「有没有正在跑的」 */
    public List<Map<String, Object>> recentTasks(int limit) {
        JsonNode list = taskList(limit);
        if (list == null) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode item : list) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("taskId", item.path("taskId").asText(null));
            row.put("status", item.path("status").asText(null));
            row.put("mode", item.path("mode").asText(null));
            row.put("done", item.path("done").asInt(0));
            row.put("total", item.path("total").asInt(0));
            row.put("stage", item.path("stage").asText(null));
            row.put("createdAt", item.path("createdAt").asText(null));
            rows.add(row);
        }
        return rows;
    }

    /**
     * 该变体是否有排队/运行中的 A/B 任务。
     * <p>
     * 用途：A/B 期间置灰人工裁决按钮（提示性，不是安全边界）。任务队列已迁到 free-eval，
     * 所以这里走 HTTP 而不是读库 —— free-ai 不再保留任何评测集合的副本。
     * <p>
     * 查不到一律返回 false：宁可让人工裁决生效，也不要因为一次查询失败把按钮变成永远不可用。
     */
    public boolean isAbRunning(String variantId) {
        if (variantId == null || variantId.isBlank()) {
            return false;
        }
        JsonNode list = taskList(50);
        if (list == null) {
            return false;
        }
        for (JsonNode item : list) {
            String status = item.path("status").asText("");
            if (!"queued".equals(status) && !"running".equals(status)) {
                continue;
            }
            if ("ab".equals(item.path("mode").asText(""))
                    && variantId.equals(item.path("variantId").asText(null))) {
                return true;
            }
        }
        return false;
    }

    private JsonNode taskList(int limit) {
        JsonNode body = get("/api/ai/eval/runs/list?page=1&pageSize=" + Math.max(1, limit));
        if (body == null) {
            return null;
        }
        JsonNode list = body.path("data").path("list");
        return list.isArray() ? list : null;
    }

    /** 生效用例集条数；取不到返回 null（不要把「取不到」显示成 0 条） */
    public Integer activeCaseCount() {
        JsonNode body = get("/api/ai/eval/cases/active");
        if (body == null) {
            return null;
        }
        JsonNode samples = body.path("data").path("samples");
        return samples.isArray() ? samples.size() : null;
    }

    /**
     * 某次 run 的逐条用例（`/api/ai/eval/regression/cases`），用于离线失败归因。
     * <p>
     * 归因留在 free-ai：它属于「质量闭环」（`/api/ai/quality/*`），而判定属于 free-eval。
     * 两者共享同一批桶名，所以这里只取数据、不重算判定。
     *
     * @return 用例数组；取不到返回 null
     */
    public JsonNode runCases(String runId) {
        if (runId == null || runId.isBlank()) {
            return null;
        }
        JsonNode body = get("/api/ai/eval/regression/cases?runId=" + runId);
        if (body == null) {
            return null;
        }
        JsonNode list = body.path("data").path("list");
        return list.isArray() ? list : null;
    }

    /**
     * 生效判据（`/api/ai/eval/policy/active`）。
     * <p>
     * 为什么总览要读它：可用率门槛 `minUsableRate` 存在判据里（改口径改数据、不发版），
     * 如果代码里再写死一个数值，就会出现「库里 0.9、代码 0.8」这种两套标准 ——
     * 而且改库里的值对判定完全没有影响，那等于这个字段是摆设。
     *
     * @return 判据的 data 节点；取不到返回 null（调用方用兜底常量）
     */
    public JsonNode activePolicy() {
        JsonNode body = get("/api/ai/eval/policy/active");
        if (body == null) {
            return null;
        }
        JsonNode data = body.path("data");
        return data.isObject() ? data : null;
    }

    private JsonNode get(String path) {
        try {
            String raw = restTemplate.getForObject("http://free-eval" + path, String.class);
            JsonNode body = aiJson.tryRead(raw);
            if (body == null) {
                return null;
            }
            // 业务码非 0 也算失败：交给调用方显示「取不到」，不要拿半截数据去渲染
            return body.path("code").asInt(-1) == 0 ? body : null;
        } catch (RuntimeException e) {
            log.debug("调用 free-eval {} 失败（总览该格显示取不到）: {}", path, e.getMessage());
            return null;
        }
    }
}

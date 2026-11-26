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
        JsonNode body = get("/api/ai/eval/runs/list?page=1&pageSize=" + Math.max(1, limit));
        if (body == null) {
            return List.of();
        }
        JsonNode list = body.path("data").path("list");
        if (!list.isArray()) {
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

    /** 生效用例集条数；取不到返回 null（不要把「取不到」显示成 0 条） */
    public Integer activeCaseCount() {
        JsonNode body = get("/api/ai/eval/cases/active");
        if (body == null) {
            return null;
        }
        JsonNode samples = body.path("data").path("samples");
        return samples.isArray() ? samples.size() : null;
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

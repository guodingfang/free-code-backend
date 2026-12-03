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
    private final long userId;
    private final String username;

    public EvalRemoteClient(
            @Qualifier("evalRemoteRestTemplate") RestTemplate restTemplate,
            AiJson aiJson,
            @Value("${ai.eval.remote-user-id:1}") long userId,
            @Value("${ai.eval.remote-username:admin}") String username) {
        this.restTemplate = restTemplate;
        this.aiJson = aiJson;
        this.userId = userId;
        this.username = username;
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

    // ---------------------------------------------------------------- 写入类（两臂对照用）

    /**
     * 起一次评测任务（`/api/ai/eval/runs/start`）。
     * <p>
     * <b>为什么 free-ai 可以直接起评测</b>：这些端点在 free-eval 上带 {@code @RequirePerm}，
     * 而权限码来自 Redis 里该用户的快照。这里用内部的 {@code X-User-Id / X-Username}
     * 传身份 —— 与 free-eval 反向调 free-ai 生成时用的是同一套约定（服务间不维护服务账号 JWT，
     * 历史上为此踩过"跑到一半 401"）。
     * <p>
     * 不是 fail-open：起不了任务就没有两臂，调用方必须收到 null 并如实告诉用户，
     * 而不是假装"已经在跑了"。
     *
     * @return 新任务 taskId；失败返回 null
     */
    public String startRun(Map<String, Object> body) {
        JsonNode payload = post("/api/ai/eval/runs/start", body);
        if (payload == null) {
            return null;
        }
        String taskId = payload.path("data").path("taskId").asText("");
        return taskId.isBlank() ? null : taskId;
    }

    /** 任务状态（`/api/ai/eval/runs/{taskId}`）；失败返回 null */
    public JsonNode taskStatus(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return null;
        }
        JsonNode body = get("/api/ai/eval/runs/" + taskId);
        JsonNode data = body == null ? null : body.path("data");
        return data != null && data.isObject() ? data : null;
    }

    /** 两臂对照（`/api/ai/eval/regression/compare`）；失败返回 null */
    public JsonNode compare(String baselineRunId, String candidateRunId) {
        if (baselineRunId == null || baselineRunId.isBlank()
                || candidateRunId == null || candidateRunId.isBlank()) {
            return null;
        }
        JsonNode body = get("/api/ai/eval/regression/compare?a=" + baselineRunId
                + "&b=" + candidateRunId);
        JsonNode data = body == null ? null : body.path("data");
        return data != null && data.isObject() ? data : null;
    }

    /**
     * 把一条候选题写进题库（`/api/ai/eval/cases/save`）。
     * <p>
     * 只有人点了 {@code accept} 才会走到这里 —— 派生是机器做的，
     * 但"这条该不该考"是判断题，机器不替团队决定。
     *
     * @return 落库后的题目（含题库生成的 id）；失败返回 null
     */
    public JsonNode saveCase(String version, Map<String, Object> sample) {
        if (version == null || version.isBlank() || sample == null) {
            return null;
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("version", version);
        body.put("sample", sample);
        JsonNode payload = post("/api/ai/eval/cases/save", body);
        JsonNode data = payload == null ? null : payload.path("data");
        return data != null && data.isObject() ? data : null;
    }

    /** 当前生效题库版本号；取不到返回 null */
    public String activeCaseSetVersion() {
        JsonNode body = get("/api/ai/eval/cases/active");
        if (body == null) {
            return null;
        }
        String version = body.path("data").path("version").asText("");
        return version.isBlank() ? null : version;
    }

    /**
     * 这道题在题库里是否**真的还存在**。
     * <p>
     * <b>为什么需要它</b>：候选上挂着 {@code caseId} 只能说明"曾经进过题库"，
     * 不能说明题目现在还在 —— 删题是另一个服务做的事，回调可能失败
     * （token 没配、服务临时不可用）。所以"页面是否被锁"这件事必须以题库为准。
     * <p>
     * 三态返回，因为"查不到"和"不存在"必须分开：
     * <ul>
     *   <li>{@code TRUE} 题还在；</li>
     *   <li>{@code FALSE} 题确实不在了（可以安全解绑）；</li>
     *   <li>{@code null} 查不了（服务不可达）—— 此时**不能**当作"不在"，
     *       否则会在题还在的情况下允许重复登记。</li>
     * </ul>
     * <p>
     * ⚠️ 这里**不能**用 {@link #get}：它把 code≠0 一律压成 null，
     * 而 1100（题不存在）恰恰是这里最需要的确定答复 —— 用它会把
     * "题没了"和"服务挂了"混成同一种 null，于是 reset 永远拒绝。
     */
    public Boolean caseExists(String caseId) {
        if (caseId == null || caseId.isBlank()) {
            return Boolean.FALSE;
        }
        JsonNode body = getAllowingBusinessError("/api/ai/eval/cases/case?id="
                + java.net.URLEncoder.encode(caseId, java.nio.charset.StandardCharsets.UTF_8));
        if (body == null) {
            // 连响应体都拿不到 → 服务不可达，无法判断
            return null;
        }
        int code = body.path("code").asInt(-1);
        // 1100 = 资源不存在：这是明确答复，题没了
        if (code == 1100) {
            return Boolean.FALSE;
        }
        if (code != 0) {
            // 其它业务码：说不清是什么情况，不猜
            return null;
        }
        JsonNode data = body.path("data");
        return data.isObject() && !data.isEmpty();
    }

    private JsonNode post(String path, Map<String, Object> body) {
        try {
            org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
            headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
            // 内部身份头：与 free-eval → free-ai 方向用的是同一套约定
            headers.set("X-User-Id", String.valueOf(userId));
            headers.set("X-Username", username);
            String raw = restTemplate.postForObject("http://free-eval" + path,
                    new org.springframework.http.HttpEntity<>(body, headers), String.class);
            JsonNode parsed = aiJson.tryRead(raw);
            if (parsed == null || parsed.path("code").asInt(-1) != 0) {
                // 业务码非 0 要记下来：最常见的是 1200「已有运行中的评测任务」（互斥），
                // 不记录的话调用方只能看到"起不来"，不知道是被前一臂挡住的。
                log.warn("调用 free-eval {} 返回非成功码: {}",
                        path, parsed == null ? "无响应" : parsed.path("message").asText(""));
                return null;
            }
            return parsed;
        } catch (RuntimeException e) {
            log.warn("调用 free-eval {} 失败: {}", path, e.getMessage());
            return null;
        }
    }

    private JsonNode get(String path) {
        JsonNode body = getAllowingBusinessError(path);
        if (body == null) {
            return null;
        }
        // 业务码非 0 也算失败：交给调用方显示「取不到」，不要拿半截数据去渲染
        return body.path("code").asInt(-1) == 0 ? body : null;
    }

    /**
     * 取原始响应体，**business code 非 0 也返回**。
     * <p>
     * 只给需要区分具体业务码的调用方用（比如 1100「不存在」是一个有效答案，
     * 不是错误）。绝大多数调用方应该用 {@link #get}：它们要的是"能不能用"，
     * 而不是"为什么不能用"。
     */
    private JsonNode getAllowingBusinessError(String path) {
        try {
            String raw = restTemplate.getForObject("http://free-eval" + path, String.class);
            return aiJson.tryRead(raw);
        } catch (RuntimeException e) {
            log.debug("调用 free-eval {} 失败: {}", path, e.getMessage());
            return null;
        }
    }
}

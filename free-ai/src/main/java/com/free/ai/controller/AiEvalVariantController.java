package com.free.ai.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.model.document.AiGenVariant;
import com.free.ai.service.GenVariantService;
import com.free.ai.support.AiJson;
import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 自动演进变体：候选 / 测试 / 采纳 / 淘汰。
 * <p>
 * 这是「越跑越强」的执行器：候选被采纳后会真的注入后续 prompt，
 * 用真实生成指标 A/B 裁决，不再靠人凭直觉改 prompt。
 */
@Tag(name = "AI 评测-变体", description = "自动演进候选的提出、A/B 裁决与人工覆盖")
@RestController
@RequestMapping("/api/ai/eval/variant")
@RequiredArgsConstructor
public class AiEvalVariantController {

    private final GenVariantService genVariantService;
    /**
     * 只用于把入库的 JSON 字符串解析成结构化对象再返回。
     * <p>
     * 库里存字符串是 Mongo 映射的硬约束（Spring Data 不能直接映射 ObjectNode，
     * 见 {@code AiEvalCaseSet} 的说明），但 **API 不该把这个存储细节暴露给前端**。
     */
    private final AiJson aiJson;

    @Operation(summary = "变体列表", description = "按创建时间倒序；status 为空返回全部")
    @GetMapping("/list")
    public R<?> list(@RequestParam(required = false) String status) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AiGenVariant variant : genVariantService.list(status)) {
            rows.add(toRow(variant, false));
        }
        return R.ok(Map.of("list", rows, "total", rows.size()));
    }

    @Operation(summary = "变体详情", description = "含 baseline/candidate/delta 指标对照")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String id) {
        AiGenVariant variant = genVariantService.detail(id);
        if (variant == null) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, "变体不存在");
        }
        return R.ok(toRow(variant, true));
    }

    @Operation(summary = "变体统计", description = "各状态数量与注入开关，用于看板显示自治进度")
    @GetMapping("/stats")
    public R<?> stats() {
        return R.ok(genVariantService.stats());
    }

    @Operation(summary = "提出候选",
            description = "内容必须是人写或模板化的短指令（不要用 LLM 自由生成）："
                    + "候选一旦被采纳会影响后续所有生成，内容需要可读可审")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/propose")
    public R<?> propose(@RequestBody Map<String, Object> body) {
        String content = body == null ? null : String.valueOf(body.get("content"));
        String scope = body == null ? null : String.valueOf(body.get("scope"));
        String reason = body == null ? null : String.valueOf(body.get("reason"));
        try {
            return R.ok(toRow(genVariantService.propose(scope, content, reason), true));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "人工裁决", description = "action: adopt / reject / retire / test；覆盖自动结果。"
            + "**A/B 进行中会被拒（1200）**：候选臂期间变体状态本来就是 adopted（注入所需），"
            + "此时人工裁决会被 A/B 结束后的自动裁决覆盖，所以直接拦住。"
            + "响应里 abRunning=true 表示该变体正在跑 A/B，前端应置灰按钮")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/decide")
    public R<?> decide(@RequestBody Map<String, Object> body) {
        String id = body == null ? null : String.valueOf(body.get("id"));
        String action = body == null ? null : String.valueOf(body.get("action"));
        try {
            return R.ok(toRow(genVariantService.decide(id, action, UserContext.getUsername()), true));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            // 正在 A/B：用 1200 而不是 1001 —— 这不是参数错，是"时机不对"，前端据此提示等待
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "记录 A/B 结果并自动裁决",
            description = "baseline/candidate 各传 {errorCount, warningCount, caseCount}。"
                    + "判据保守：只有错误数或警告数确实变少才采纳，任一指标变差一律淘汰")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/ab-result")
    public R<?> abResult(@RequestBody Map<String, Object> body) {
        String id = body == null ? null : String.valueOf(body.get("id"));
        Map<String, Integer> baseline = asMetricMap(body == null ? null : body.get("baseline"));
        Map<String, Integer> candidate = asMetricMap(body == null ? null : body.get("candidate"));
        boolean autoDecide = body == null || !"false".equals(String.valueOf(body.get("autoDecide")));
        try {
            return R.ok(genVariantService.recordAbResult(id, baseline, candidate, autoDecide));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Integer> asMetricMap(Object raw) {
        Map<String, Integer> result = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            map.forEach((key, value) -> {
                try {
                    result.put(String.valueOf(key), value == null ? 0 : Integer.parseInt(String.valueOf(value)));
                } catch (NumberFormatException e) {
                    result.put(String.valueOf(key), 0);
                }
            });
        }
        return result;
    }

    /**
     * 把一个变体转成响应行。
     * <p>
     * <b>为什么 metric 要解析成对象</b>：库里存的是 JSON 字符串（Mongo 映射约束），
     * 但直接返回字符串会让前端拿到 {@code "{\"errorCount\":0,...}"} 这种转义文本 ——
     * {@code detail.baselineMetric.errorCount} 是 {@code undefined}，页面上只能显示一坨原始 JSON。
     * 这是存储细节泄漏到 API，不是前端该处理的复杂度。
     * <p>
     * <b>三个接口的字段集是刻意不同的</b>（前端要知道，否则会以为数据丢了）：
     * <ul>
     *   <li>{@code /list} 不含 metric —— 列表页只显示状态与内容，一百条变体各带三个指标没必要；</li>
     *   <li>{@code /detail}、{@code /decide}、{@code /propose} 含 metric ——
     *       它们要么是详情、要么是写操作回传完整对象供前端直接更新，省一次往返。</li>
     * </ul>
     * 三处 metric **形状完全一致**，前端可以用同一个解析函数。
     */
    private Map<String, Object> toRow(AiGenVariant variant, boolean withMetrics) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", variant.getId());
        row.put("scope", variant.getScope());
        row.put("content", variant.getContent());
        row.put("status", variant.getStatus());
        row.put("reason", variant.getReason());
        row.put("version", variant.getVersion());
        row.put("decidedBy", variant.getDecidedBy());
        row.put("createdAt", variant.getCreatedAt());
        row.put("decidedAt", variant.getDecidedAt());
        row.put("lastEvaluatedAt", variant.getLastEvaluatedAt());
        // 正在 A/B 中：前端据此置灰「采纳/淘汰」并把状态显示成「A/B 进行中」，
        // 而不是照实显示 adopted（候选臂必须 injected，状态会是 adopted）
        row.put("abRunning", genVariantService.isAbRunning(variant.getId()));
        if (withMetrics) {
            row.put("baselineMetric", metricNode(variant.getBaselineMetricJson()));
            row.put("candidateMetric", metricNode(variant.getCandidateMetricJson()));
            row.put("delta", metricNode(variant.getDeltaJson()));
        }
        return row;
    }

    /**
     * JSON 字符串 → 结构化节点。
     * <p>
     * 解析失败时**返回原字符串而不是 null**：前端能据此显示"指标数据不可解析"
     * 并保留原文排查；返回 null 会让界面变成空白，连"这条有没有数据"都看不出来。
     */
    private Object metricNode(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        JsonNode node = aiJson.tryRead(json);
        return node == null ? json : node;
    }
}

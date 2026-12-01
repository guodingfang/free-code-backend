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
 * 演进变体：候选 / 采纳 / 淘汰，全部人工。
 * <p>
 * 采纳后会真的注入后续 prompt —— 这是它和「规则台账」唯一的共同点，
 * 区别在于变体是**人写的一整段指令**（≤2000 字），规则是机器挖的单句约束（≤120 字）。
 * <p>
 * <b>A/B 自动裁决已移除</b>（2026-11-30）：11 条题时 1 条 = 9pt，而模型同题三轮会
 * 4/11、9/11、7/11 波动，两臂差值落在噪声里。现在没有"自动验证中"这种状态。
 */
@Tag(name = "AI 评测-变体", description = "人工创作的整段指令：提出 / 采纳 / 淘汰")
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

    @Operation(summary = "人工裁决", description = "action: adopt / reject / retire。"
            + "采纳前会校验正文可读（它会被拼进每一次生成）；不可读返回 1001")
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
            // 状态不对（已退役等）：用 1200 而不是 1001 —— 这不是参数错，是"时机不对"
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    /**
     * 把一个变体转成响应行。
     * <p>
     * <b>为什么 metric 要解析成对象</b>：库里存的是 JSON 字符串（Mongo 映射约束），
     * 但直接返回字符串会让前端拿到 {@code "{\"errorCount\":0,...}"} 这种转义文本 ——
     * {@code detail.baselineMetric.errorCount} 是 {@code undefined}，页面上只能显示一坨原始 JSON。
     * 这是存储细节泄漏到 API，不是前端该处理的复杂度。
     * <p>
     * <b>metric 现在是只读的历史数据</b>：A/B 自动裁决已移除（2026-11-30），
     * 这几个字段不会再被写入新值，只用于回顾「当初这条变体是靠什么被采纳的」。
     * 迁移到 items 时它们会转存进 items 的 evidence，届时可以整个去掉。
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

package com.free.ai.controller;

import com.free.ai.model.document.AiQualityItem;
import com.free.ai.service.ItemEffectService;
import com.free.ai.service.ItemService;
import com.free.ai.service.MemoryUsageService;
import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Agent 记忆（原「自成长 · 质量项台账」）。
 * <p>
 * <b>这里只有一种东西</b>：{@code ai_quality_items} 里的一条记忆。
 * 它可能是机器从校验错误挖的规则、人写的约束、从人改页面学到的经验 ——
 * 但对调用方来说只有三个问题：**现在生效吗、注入到哪、有没有用**。
 * <p>
 * 「预览」是这一组里最重要的端点：它让人在生效前看到"这次到底会注入哪几句"。
 * 没有它，任何"自动学到的东西"都只能靠信任；而这个系统的信任成本极高 ——
 * 一条错项会跟着每一次生成，看板却完全看不出来。
 * <p>
 * 「最近命中」（{@code /usages}）回答另一个问题：**它到底有没有被用上**。
 * 注入计数只给累计数，看不到"最近一次生成用了哪几条"。
 */
@Tag(name = "AI 记忆-台账",
        description = "唯一的注入来源：机器挖的规则 + 人写的约束；可预览、可停用")
@RestController
@RequestMapping("/api/ai/quality/items")
@RequiredArgsConstructor
public class AiQualityItemController {

    private final ItemService itemService;
    private final ItemEffectService itemEffectService;
    private final MemoryUsageService memoryUsageService;

    @Operation(summary = "项列表",
            description = "status: pending / active / retired；type: RULE / VARIANT；"
                    + "source: auto-metric / auto-eval / auto-suggestion / manual。"
                    + "都可省略。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @GetMapping
    public R<?> list(@RequestParam(required = false) String status,
                     @RequestParam(required = false) String type,
                     @RequestParam(required = false) String source) {
        List<Map<String, Object>> rows = itemService.list(status, type, source);
        return R.ok(Map.of("list", rows, "total", rows.size()));
    }

    @Operation(summary = "项统计", description = "各状态条数 + 生效项按来源分布 + 裁决分布")
    @RequirePerm("ai:eval:manage")
    @GetMapping("/stats")
    public R<?> stats() {
        return R.ok(itemService.stats());
    }

    @Operation(summary = "最近命中：哪些生成用到了哪些记忆",
            description = "query: days（默认 30，上限 180）、limit（默认 20，上限 100）。"
                    + "只读 ai_gen_metrics.lessonIds —— **只统计实际记在 metric 上的注入**，"
                    + "没有记录不等于没有命中。返回 total（窗口内用过记忆的生成次数）、"
                    + "hitTotal（lessonIds 条数合计）、bySource（user/eval）、"
                    + "usages（最近 N 条，含 messageId/traceId/scene/source/createdAt/items）。"
                    + "不返回 prompt / schema")
    @RequirePerm("ai:eval:manage")
    @GetMapping("/usages")
    public R<?> usages(@RequestParam(required = false) Integer days,
                       @RequestParam(required = false) Integer limit) {
        return R.ok(memoryUsageService.usages(
                days == null ? 0 : days, limit == null ? 0 : limit));
    }

    @Operation(summary = "项详情")
    @RequirePerm("ai:eval:manage")
    @GetMapping("/{id}")
    public R<?> detail(@PathVariable String id) {
        Map<String, Object> row = itemService.detail(id);
        return row == null
                ? R.fail(com.free.common.constant.ResultCode.NOT_FOUND, "项不存在: " + id)
                : R.ok(row);
    }

    @Operation(summary = "手动新增",
            description = "body: {type, title, text, layers?, appliesTo?, whenKeywords?, "
                    + "targetCodes?, note?}。手动项**直接生效**、不需要证据、永不自动退役")
    @RequirePerm("ai:eval:manage")
    @PostMapping
    public R<?> create(@RequestBody Map<String, Object> body) {
        try {
            AiQualityItem item = itemService.create(body, UserContext.getUsername());
            return R.ok(itemService.detail(item.getId()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "编辑项",
            description = "只有手动创建的项或待处理的项可以编辑；自动项的正文由挖掘器维护，改了会被覆盖")
    @RequirePerm("ai:eval:manage")
    @PutMapping("/{id}")
    public R<?> update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        try {
            itemService.update(id, body, UserContext.getUsername());
            return R.ok(itemService.detail(id));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "裁决项",
            description = "body: {action: activate|retire|ignore, text?, reason?}。"
                    + "**activate 时正文不能为空** —— 没有正文就没有任何东西能进 prompt，"
                    + "这条约束是「采纳即注入」能成立的前提。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/{id}/decide")
    public R<?> decide(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body) {
        String action = body == null ? null : asText(body.get("action"));
        String text = body == null ? null : asText(body.get("text"));
        String reason = body == null ? null : asText(body.get("reason"));
        try {
            AiQualityItem item = itemService.decide(id, action, text, reason,
                    UserContext.getUsername());
            return R.ok(Map.of("id", item.getId(), "status", item.getStatus(),
                    "text", item.getText() == null ? "" : item.getText()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            // 状态不对不是系统错误：前端据此刷新列表，而不是报"系统异常"
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "批量裁决",
            description = "body: {ids:[...], action}。**不整体回滚**：返回逐条结果，"
                    + "单条失败不影响其余（失败原因往往只是状态已变）")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/decide-batch")
    public R<?> decideBatch(@RequestBody Map<String, Object> body) {
        Object raw = body == null ? null : body.get("ids");
        List<String> ids = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    ids.add(String.valueOf(item));
                }
            }
        }
        if (ids.isEmpty()) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "ids 不能为空");
        }
        return R.ok(itemService.decideBatch(ids, body == null ? null : asText(body.get("action")),
                UserContext.getUsername()));
    }

    @Operation(summary = "删除项（物理删除，不可恢复）",
            description = "body: {id}。与「停用（retire）」不同：直接删除台账记录、不再出现在列表/统计里；"
                    + "历史埋点中的命中保留，会在「最近命中」里显示「（已删除）」。"
                    + "自动挖掘项删除后若证据仍在，下一轮挖掘可能重新生成。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/delete")
    public R<?> delete(@RequestBody(required = false) Map<String, Object> body) {
        String id = body == null ? null : asText(body.get("id"));
        if (id == null || id.isBlank()) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "id 不能为空");
        }
        try {
            return R.ok(itemService.delete(id, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, e.getMessage());
        }
    }

    @Operation(summary = "批量删除项（物理删除，不可恢复）",
            description = "body: {ids:[...]}。**不整体回滚**：返回 {total, succeeded, failed, results:[{id, ok, deleted?, message?}]}，"
                    + "单条失败不影响其余。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/delete-batch")
    public R<?> deleteBatch(@RequestBody Map<String, Object> body) {
        Object raw = body == null ? null : body.get("ids");
        List<String> ids = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    ids.add(String.valueOf(item).trim());
                }
            }
        }
        if (ids.isEmpty()) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "ids 不能为空");
        }
        return R.ok(itemService.deleteBatch(ids, UserContext.getUsername()));
    }

    @Operation(summary = "预览本次会注入哪几条（走真实装配流程）",
            description = "body: {layer: act|plan|reason, scene?, message?, pageSchema?, itemId?}。"
                    + "与真实注入**同一套装配代码**（含段内配额与总预算），只不写库、不计数。"
                    + "返回 count/chars/**block（模型真正会读到的原文）**/逐条正文/冲突对；"
                    + "给了 itemId 时额外返回 target.gates —— 逐闸门回答「这一条为什么没进」"
                    + "（不是 active / 层不对 / 场景不在白名单 / 关键词没命中 / 页面没那个组件 / 被预算挤掉）")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/preview")
    public R<?> preview(@RequestBody(required = false) Map<String, Object> body) {
        String layer = body == null ? null : asText(body.get("layer"));
        String scene = body == null ? null : asText(body.get("scene"));
        String message = body == null ? null : asText(body.get("message"));
        Object schema = body == null ? null : body.get("pageSchema");
        String itemId = body == null ? null : asText(body.get("itemId"));
        return R.ok(itemService.preview(layer, scene, message, schema, itemId));
    }

    @Operation(summary = "立即挖掘一轮",
            description = "body: {days?}。幂等：重复跑只刷新证据，不重置人工裁决")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/refresh")
    public R<?> refresh(@RequestBody(required = false) Map<String, Object> body) {
        int days = body != null && body.get("days") instanceof Number n ? n.intValue() : 0;
        return R.ok(itemService.refresh(days));
    }

    @Operation(summary = "立即回写效果",
            description = "对已激活且观察期满 7 天的项，比较注入组与基线组的目标错误率；"
                    + "变差的**机械自动项**自动退役（人写的只标裁决，不自动关）。"
                    + "正常由定时任务跑，这个入口供运维立刻看结果")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/effects")
    public R<?> writeback() {
        return R.ok(itemEffectService.writebackEffects());
    }

    @Operation(summary = "某一层当前生效的项（只给 id 与正文）",
            description = "供 Agent 拉取 reason 层规则用：ReAct 决策是一次独立的 LLM 调用，"
                    + "看不到 free-ai 的 prompt，所以那层必须由 Agent 自己取回。"
                    + "不需要 ai:eval:manage —— 这些内容本身就是「平台已知缺陷」，对编辑者可见是刻意的")
    @GetMapping("/active")
    public R<?> active(@RequestParam(defaultValue = "reason") String layer) {
        return R.ok(Map.of("items", itemService.activeForLayer(layer)));
    }

    private static String asText(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }
}

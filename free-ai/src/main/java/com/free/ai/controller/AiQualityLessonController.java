package com.free.ai.controller;

import com.free.ai.model.document.AiGenLesson;
import com.free.ai.service.LessonEffectService;
import com.free.ai.service.LessonService;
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
import java.util.List;
import java.util.Map;

/**
 * 学到了什么规则、它现在有没有生效、它到底有没有用。
 * <p>
 * 与 {@code /api/ai/quality/suggestions} 的区别：建议是**给人看的待办**，
 * 规则是**真的会注入到 prompt 里的东西**。所以这里的每个写操作都需要
 * {@code ai:eval:manage}，而预览端点尤其重要 ——
 * 它是唯一能让人在上线前确认"模型会看到什么"的入口。
 */
@Tag(name = "AI 质量-规则台账",
        description = "机器从失败里挖出的单条约束；分层注入 act / plan / reason，可预览、可退役")
@RestController
@RequestMapping("/api/ai/quality/lessons")
@RequiredArgsConstructor
public class AiQualityLessonController {

    private final LessonService lessonService;
    private final LessonEffectService lessonEffectService;

    @Operation(summary = "规则列表",
            description = "status 为空返回全部；kind 见 PROP_TYPE / UNKNOWN_PROP / REQUIREMENT / "
                    + "EVAL_CHECK / ACTION 等。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @GetMapping
    public R<?> list(@RequestParam(required = false) String status,
                     @RequestParam(required = false) String kind) {
        List<Map<String, Object>> rows = lessonService.list(status, kind);
        return R.ok(Map.of("list", rows, "total", rows.size()));
    }

    @Operation(summary = "规则统计", description = "各状态条数 + 生效规则的裁决分布")
    @RequirePerm("ai:eval:manage")
    @GetMapping("/stats")
    public R<?> stats() {
        return R.ok(lessonService.stats());
    }

    @Operation(summary = "裁决规则",
            description = "body: {id, action: activate|retire|graduate, text?}。"
                    + "text 给了就顺便改正文（会过可读性校验）。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/decide")
    public R<?> decide(@RequestBody Map<String, Object> body) {
        String id = body == null || body.get("id") == null ? null : String.valueOf(body.get("id"));
        String action = body == null || body.get("action") == null
                ? null : String.valueOf(body.get("action"));
        String text = body == null || body.get("text") == null ? null : String.valueOf(body.get("text"));
        try {
            AiGenLesson lesson = lessonService.decide(id, action, text, UserContext.getUsername());
            return R.ok(Map.of("id", lesson.getId(), "status", lesson.getStatus(),
                    "text", lesson.getText() == null ? "" : lesson.getText()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            // 状态不对不是系统错误：前端据此刷新列表，而不是报"系统异常"
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "预览本次会注入哪几条",
            description = "body: {layer: act|plan|reason, scene?, message?, pageSchema?}。"
                    + "返回条数、总字符数、逐条正文。不写库、不计数。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/preview")
    public R<?> preview(@RequestBody(required = false) Map<String, Object> body) {
        String layer = body == null ? null : asText(body.get("layer"));
        String scene = body == null ? null : asText(body.get("scene"));
        String message = body == null ? null : asText(body.get("message"));
        Object schema = body == null ? null : body.get("pageSchema");
        return R.ok(lessonService.preview(layer, scene, message, schema));
    }

    @Operation(summary = "立即挖取",
            description = "body: {days?}。幂等：重复跑只刷新证据，不重置人工裁决。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/refresh")
    public R<?> refresh(@RequestBody(required = false) Map<String, Object> body) {
        int days = body != null && body.get("days") instanceof Number n ? n.intValue() : 0;
        return R.ok(lessonService.refresh(days));
    }

    @Operation(summary = "立即回写效果",
            description = "对已激活且观察期满 7 天的规则，比较注入组与基线组的目标错误率；"
                    + "变差自动退役。正常由定时任务跑，这个入口供运维立刻看结果。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/effects")
    public R<?> writeback() {
        return R.ok(lessonEffectService.writebackEffects());
    }

    @Operation(summary = "某一层当前生效的规则（只给 id 与正文）",
            description = "供 Agent 拉取 reason 层（ReAct 决策）规则。"
                    + "决策是一次独立的 LLM 调用，看不到 free-ai 的 prompt，所以那层规则必须由 Agent 自己取回。"
                    + "需要登录，但不需要 ai:eval:manage —— 这些内容本身就是"
                    + "「平台已知缺陷」，对编辑者可见是刻意的；若将来规则里出现敏感信息，应改成内部 token 校验")
    @GetMapping("/active")
    public R<?> active(@RequestParam(defaultValue = "reason") String layer) {
        return R.ok(Map.of("lessons", lessonService.activeForLayer(layer)));
    }

    @Operation(summary = "批量裁决",
            description = "body: {ids:[...], action: activate|retire|graduate}。"
                    + "不整体回滚：返回逐条结果，单条失败不影响其余。需 ai:eval:manage")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/decide-batch")
    @SuppressWarnings("unchecked")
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
        String action = body == null ? null : asText(body.get("action"));
        return R.ok(lessonService.decideBatch(ids, action, UserContext.getUsername()));
    }

    private static String asText(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }
}

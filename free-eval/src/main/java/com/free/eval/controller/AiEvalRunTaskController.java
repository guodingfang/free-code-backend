package com.free.eval.controller;

import com.free.eval.service.EvalRunTaskService;
import com.free.eval.support.EvalStage;
import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 评测运行任务：页面点一下就排队，runner 拉取执行。
 * <p>
 * 权限拆成两级：{@code ai:eval:run} 能跑不能改判据，{@code ai:eval:manage} 才能改口径。
 * 这样"跑一次回归"这种日常动作不必给写权限。
 */
@Tag(name = "AI 评测-运行任务", description = "页面发起评测、查看进度、取消；runner 拉取与上报")
@RestController
@RequestMapping("/api/ai/eval/runs")
@RequiredArgsConstructor
public class AiEvalRunTaskController {

    private final EvalRunTaskService evalRunTaskService;

    @Operation(summary = "发起评测",
            description = "body: {mode: struct|full|ab, caseIds?: [], repeat?: 1, variantId?}。"
                    + "**mode=ab 是变体 A/B**：必须提供 variantId，且用例数 ≥5；"
                    + "runner 会先置变体为 testing 跑基线臂、再置 adopted 跑候选臂、"
                    + "最后强制恢复 testing 并调 ab-result 自动裁决。"
                    + "这一步替代了原来前端那个「标记测试中」按钮 —— 它只改状态、不触发任何生成，"
                    + "用户以为测了其实什么都没发生，而「采纳」却会立即影响所有生产生成。"
                    + "同一时刻只允许一个运行中任务；同参数 10 分钟内重复提交返回已有任务（reused=true）。"
                    + "响应带 estimate（预计生成次数/分钟/tokens），页面据此二次确认")
    @RequirePerm("ai:eval:run")
    @PostMapping("/start")
    public R<?> start(@RequestBody(required = false) Map<String, Object> body) {
        try {
            return R.ok(evalRunTaskService.start(body, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            // 参数/门槛不满足（缺 variantId、A/B 用例不足 5 条…）→ 1001，把原因说清楚。
            // 不捕获会落到全局兜底变成 5000「服务端未知异常」，
            // 前端会当成后端故障去重试/告警，而真正的问题是"你没选变体"。
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            // 已有活动任务 → 1200 业务校验失败，前端据此展示"请先等它结束"
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "成本预告",
            description = "不建任务：返回预计生成次数、分钟数、tokens。页面在二次确认前调用。"
                    + "mode=struct|full|ab：ab 两臂各跑一遍，生成数翻倍且响应带 arms=2；"
                    + "full 需浏览器，响应 needsBrowser=true。缺省按 struct。")
    @GetMapping("/estimate")
    public R<?> estimate(@RequestParam(required = false) List<String> caseIds,
                         @RequestParam(defaultValue = "1") int repeat,
                         @RequestParam(required = false) String mode) {
        return R.ok(evalRunTaskService.estimate(
                caseIds == null ? List.of() : caseIds, repeat, mode));
    }

    @Operation(summary = "阶段码清单",
            description = "stage 是稳定枚举（不是自由文本）。前端用它决定图标/文案，"
                    + "中文展示文案走任务里的 stageText；老数据可能缺 stageText，此时按本清单自行映射")
    @GetMapping("/stages")
    public R<?> stages() {
        // 显式暴露清单，而不是让前端去猜：早期 stage 混了中英文自由文本，
        // 「drift / apply / publish」这类漂移时代的死值也在里面，前端无法可靠映射。
        return R.ok(EvalStage.all());
    }

    @Operation(summary = "任务详情", description = "页面轮询用；progress 是 0–100 整数")
    @GetMapping("/{taskId}")
    public R<?> status(@PathVariable String taskId) {
        try {
            return R.ok(evalRunTaskService.status(taskId));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, e.getMessage());
        }
    }

    @Operation(summary = "最近任务", description = "按创建时间倒序，最多 20 条")
    @GetMapping("/list")
    public R<?> list(@RequestParam(defaultValue = "5") int limit) {
        return R.ok(Map.of("list", evalRunTaskService.recent(limit)));
    }

    @Operation(summary = "取消任务",
            description = "queued 立即终态；running 标记取消，runner 下次心跳时放弃")
    @RequirePerm("ai:eval:run")
    @PostMapping("/{taskId}/cancel")
    public R<?> cancel(@PathVariable String taskId) {
        try {
            return R.ok(evalRunTaskService.cancel(taskId, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, e.getMessage());
        } catch (IllegalStateException e) {
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "runner 认领任务",
            description = "拉模式：没任务时返回 task=null（不是错误，runner 继续轮询）。"
                    + "认领写租约，租约过期的 running 任务可被其它 runner 接管")
    @RequirePerm("ai:eval:run")
    @PostMapping("/claim")
    public R<?> claim(@RequestBody Map<String, Object> body) {
        String runnerId = body == null ? null : text(body.get("runnerId"));
        // ⚠️ 必须用 text() 而不是 String.valueOf()：
        // `String.valueOf((Object) null)` 返回**字符串 "null"**，
        // 后端会把它当作一个真实模式名归一化成 struct → ab 任务永远匹配不上。
        // 这个坑之前被"默认值刚好是 struct"掩盖了，加 ab 模式才暴露。
        String mode = body == null ? null : text(body.get("mode"));
        try {
            return R.ok(evalRunTaskService.claim(runnerId, mode));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "runner 上报进度/终态",
            description = "body: {stage?, done?, total?, status?, runId?, error?}；"
                    + "只报进度不报 status 时续约。非租约持有者上报会被拒（避免抢走后互相覆盖）")
    @RequirePerm("ai:eval:run")
    @PostMapping("/{taskId}/report")
    public R<?> report(@PathVariable String taskId, @RequestBody Map<String, Object> body) {
        String runnerId = body == null ? null : text(body.get("runnerId"));
        try {
            return R.ok(evalRunTaskService.report(taskId, runnerId, body));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    /**
     * 可空的文本转换：把 JSON 里的 {@code null} 与字面量 {@code "null"} 都归一成 {@code null}。
     * <p>
     * 直接用 {@code String.valueOf(null)} 会得到 {@code "null"} 这个**非空字符串**，
     * 后续 {@code StringUtils.hasText} 会认为它有值 —— 本次 ab 任务领不到就是它造成的。
     */
    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String raw = String.valueOf(value).trim();
        return raw.isEmpty() || "null".equalsIgnoreCase(raw) ? null : raw;
    }
}

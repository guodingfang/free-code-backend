package com.free.eval.controller;

import com.free.common.constant.ResultCode;
import com.free.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 已删除的评测端点：明确告诉调用方「换用哪个」，而不是回一个语焉不详的 5000。
 * <p>
 * 为什么需要它：这三组端点（漂移 / 基线 / 告警）在 2026-11-26 被删除，但路径仍在
 * `/api/ai/eval/**` 下，网关会把它转发到本服务。没有对应 handler 时 Spring 抛
 * `NoHandlerFoundException`，经全局异常处理兜成 **5000 服务端异常** ——
 * 前端看到的是"服务坏了"，而真相是"这个接口没了，改用另一个"。
 * 两者排查方向完全不同：前者会去查日志和服务状态，后者只需改一行 URL。
 * <p>
 * 删掉本类的前提是确认前端已完全不调用这三组路径（`DriftTab.tsx` 等已改造）。
 */
@Tag(name = "AI 评测-已废弃端点", description = "仅用于返回明确的迁移指引；不要新增功能")
@RestController
@RequestMapping("/api/ai/eval")
public class DeprecatedEvalController {

    private static final String DRIFT_HINT =
            "结构漂移已删除（它把\"换了个等价接口\"也算成破坏性变更，与「页面是否可用」冲突）。"
                    + "请改用 GET /api/ai/eval/regression/latest：比的是可用率本身与退步用例，"
                    + "字段 usableRate / regressed / delta / crossMetricVersion。";

    private static final String BASELINE_HINT =
            "结构基线已删除。可用率回归不需要基线快照 —— 它直接比历次 run 的可用率，"
                    + "请改用 GET /api/ai/eval/regression/latest。";

    private static final String ALERT_HINT =
            "评测告警已删除（原实现依赖已废弃的漂移数据）。退化判断改看 "
                    + "GET /api/ai/eval/regression/latest 的 regressed 字段；"
                    + "如需通知，请在前端或运维侧基于该字段自行接入。";

    @Operation(summary = "已废弃：结构漂移", description = "返回 1100 + 迁移指引")
    @GetMapping({"/drift/latest", "/drift/status", "/drift/runs", "/drift/trend", "/drift/detail"})
    public R<?> drift() {
        return R.fail(ResultCode.NOT_FOUND, DRIFT_HINT);
    }

    @Operation(summary = "已废弃：结构基线", description = "返回 1100 + 迁移指引")
    @GetMapping({"/baseline/latest", "/baseline/list", "/baseline/detail"})
    public R<?> baseline() {
        return R.fail(ResultCode.NOT_FOUND, BASELINE_HINT);
    }

    @Operation(summary = "已废弃：评测告警", description = "返回 1100 + 迁移指引")
    @GetMapping({"/alert/config", "/alert/runs"})
    public R<?> alert() {
        return R.fail(ResultCode.NOT_FOUND, ALERT_HINT);
    }

    /** 写操作同样给指引：漂移发布 / 基线审批都是已删除的动作 */
    @Operation(summary = "已废弃：漂移发布 / 基线审批")
    @PostMapping({"/drift/publish", "/baseline/approve"})
    public R<?> deprecatedWrite() {
        return R.fail(ResultCode.NOT_FOUND,
                "该写操作已删除。评测结果由 free-eval 的执行器自动落库（ai_eval_runs），"
                        + "不需要手工 publish；可用率回归见 GET /api/ai/eval/regression/latest。");
    }
}

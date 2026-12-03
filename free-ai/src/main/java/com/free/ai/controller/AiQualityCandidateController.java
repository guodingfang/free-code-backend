package com.free.ai.controller;

import com.free.ai.service.CandidateService;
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
 * 候选题：从协作样本派生的题，等人确认后进题库。
 * <p>
 * <b>挂在 /api/ai/eval/candidates 而不是 /api/ai/quality/</b>：
 * 它是「待入库的题」，属于评测域。原料（协作样本）在生成域，
 * 但产物是题 —— 按产物归属分模块，而不是按原料来源。
 * 网关照 growth / variant 的先例把它路由到 free-ai（表在 free_ai）。
 * <p>
 * <b>三层控制权</b>：触发可自动、派生是确定性代码（零 LLM）、
 * <b>进题库只有人 accept</b>。
 * <p>
 * 审核界面必须能看到四样：需求原文、改动摘要（人删了/加了什么）、
 * 派生断言 + 每条的 why、最终版结构。缺一样人就只能盲收。
 */
@Tag(name = "AI 评测-候选题",
        description = "从「AI 初稿 → 人最终版」派生的题目；人确认后才进题库")
@RestController
@RequestMapping("/api/ai/eval/candidates")
@RequiredArgsConstructor
public class AiQualityCandidateController {

    private final CandidateService candidateService;

    @Operation(summary = "从样本生成候选",
            description = "body: {days?, limit?, requireEdited?}。"
                    + "只读真实流量（评测样本不能当考题来源）；"
                    + "同一需求只出一条（取改动最多的那条样本）；"
                    + "已有候选的需求会跳过（被拒过的也不会反复冒出来）")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/generate")
    public R<?> generate(@RequestBody(required = false) Map<String, Object> body) {
        int days = body != null && body.get("days") instanceof Number n ? n.intValue() : 30;
        int limit = body != null && body.get("limit") instanceof Number n ? n.intValue() : 20;
        boolean requireEdited = body != null
                && Boolean.parseBoolean(String.valueOf(body.get("requireEdited")));
        return R.ok(candidateService.generate(days, limit, requireEdited));
    }

    @Operation(summary = "候选列表",
            description = "status: candidate / accepted / rejected（空则全部）。"
                    + "按改动规模降序 —— 人改得越多，越可能是模型真正不会的东西")
    @RequirePerm("ai:eval:manage")
    @GetMapping
    public R<?> list(@RequestParam(required = false) String status) {
        List<Map<String, Object>> rows = candidateService.list(status);
        return R.ok(Map.of("list", rows, "total", rows.size()));
    }

    @Operation(summary = "候选统计")
    @RequirePerm("ai:eval:manage")
    @GetMapping("/stats")
    public R<?> stats() {
        return R.ok(candidateService.stats());
    }

    @Operation(summary = "候选详情",
            description = "含完整 expect、每条断言的 why、needsConfirm（观测值≠要求值的部分）、"
                    + "gaps（派生没做成的部分及原因）")
    @RequirePerm("ai:eval:manage")
    @GetMapping("/{id}")
    public R<?> detail(@PathVariable String id) {
        Map<String, Object> row = candidateService.detail(id);
        return row == null
                ? R.fail(com.free.common.constant.ResultCode.NOT_FOUND, "候选不存在: " + id)
                : R.ok(row);
    }

    @Operation(summary = "接受候选 → 写进题库",
            description = "body: {name?, category?, expect?, expectNotes?, removeKeys?}。"
                    + "派生只是初稿：人可以改严（把观测到的 3 列改成 4 列）"
                    + "也可以改松（removeKeys 删掉不认可的断言）。"
                    + "**没有生效题库版本时会拒绝** —— 候选无处可落，不静默丢弃")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/{id}/accept")
    public R<?> accept(@PathVariable String id,
                       @RequestBody(required = false) Map<String, Object> body) {
        try {
            return R.ok(candidateService.accept(id, body, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            // 状态不对 / 没有生效版本：不是系统故障，前端据此提示下一步该做什么
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "拒绝候选",
            description = "body: {reason?}。记原因是为了事后回答「为什么这条没进题库」")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/{id}/reject")
    public R<?> reject(@PathVariable String id,
                       @RequestBody(required = false) Map<String, Object> body) {
        String reason = body == null || body.get("reason") == null
                ? null : String.valueOf(body.get("reason"));
        try {
            return R.ok(candidateService.reject(id, reason, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "解除候选的题库绑定（人自救）",
            description = "用在一个页面被「已是一道题」锁死、而题库里其实已经没有那道题的时候"
                    + "（删题后的自动回调失败会造成这个状态 —— token 未配或服务临时不可用时"
                    + "回调会静默失效，那时人没有任何出路）。"
                    + "**会先确认那道题真的不在题库**：还在就拒绝（否则同一页面会有两道题）；"
                    + "题库查不到也拒绝（不能把「查不到」当成「不存在」）。"
                    + "正常情况不需要用它 —— 删题会自动解绑")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/{id}/reset")
    public R<?> reset(@PathVariable String id) {
        try {
            return R.ok(candidateService.reset(id, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }
}

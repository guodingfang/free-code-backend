package com.free.ai.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.service.EvalBaselineService;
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

import java.util.Map;

/**
 * 评测结构基线。
 * <p>
 * 漂移比对需要「上一次的结构」作对照。这里把它落库，
 * 取代原先的磁盘目录（`docs/eval/live/&lt;run&gt;/schemas/`）——
 * 那个路径相对进程工作目录解析，`java -jar` 从仓库根启动就指到仓库外，
 * 导致前端看板长期读不到基线。
 */
@Tag(name = "AI 评测-结构基线", description = "每个用例 PageSchema 快照，供漂移比对")
@RestController
@RequestMapping("/api/ai/eval/baseline")
@RequiredArgsConstructor
public class AiEvalBaselineController {

    private final EvalBaselineService evalBaselineService;

    @Operation(summary = "取最近一次基线",
            description = "excludeRunId 用于「排除自己当基线」；含 schemas，供脚本做逐用例漂移比对。"
                    + "库为空时返回 code=0 + data=null")
    @GetMapping("/latest")
    public R<?> latest(@RequestParam(required = false) String excludeRunId) {
        return R.ok(evalBaselineService.latest(excludeRunId));
    }

    @Operation(summary = "基线列表", description = "不含 schemas，只给 runId 与用例数")
    @GetMapping("/list")
    public R<?> list() {
        return R.ok(Map.of("list", evalBaselineService.versions()));
    }

    @Operation(summary = "指定 run 的基线", description = "含 schemas")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String runId) {
        Map<String, Object> view = evalBaselineService.byRunId(runId);
        if (view == null) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, "基线不存在");
        }
        return R.ok(view);
    }

    @Operation(summary = "保存基线",
            description = "body: {runId, caseSetVersion, generatedAt, expectedCaseCount, schemas:{caseId: PageSchema}}；"
                    + "同 runId 重复保存为覆盖。**子集运行会自动合并**：expectedCaseCount 小于生效用例集条数时，"
                    + "本次产出的用例覆盖到上一份基线上，其余原样保留（早期是拒绝保存，但调试跑本身合法，"
                    + "且已被污染的历史数据不会因此恢复）。wholeRun=false 时响应带 mergedFromRunId。"
                    + "体积较大（每 run 上百 KB），只存结构不存提示词")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/save")
    public R<?> save(@RequestBody JsonNode body) {
        if (body == null || !body.isObject()) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "body 必须是 JSON 对象");
        }
        String runId = body.path("runId").asText(null);
        String version = body.path("caseSetVersion").asText(null);
        String generatedAt = body.path("generatedAt").asText(null);
        Integer expected = body.hasNonNull("expectedCaseCount")
                ? body.path("expectedCaseCount").asInt() : null;
        boolean allowPartial = body.path("allowPartial").asBoolean(false);
        try {
            return R.ok(evalBaselineService.save(runId, version, generatedAt,
                    body.get("schemas"), expected, allowPartial, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }
}

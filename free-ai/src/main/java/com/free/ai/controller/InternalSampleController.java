package com.free.ai.controller;

import com.free.ai.service.CandidateService;
import com.free.ai.service.SampleCaptureService;
import com.free.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 服务间内部接口：协作样本。
 * <p>
 * 网关不路由 {@code /internal/**}；调用方必须带 {@code X-Internal-Token}
 * （见 {@link com.free.ai.config.InternalTokenInterceptor}）。
 */
@Tag(name = "内部接口-协作样本", description = "仅供服务间调用，需 X-Internal-Token")
@RestController
@RequestMapping("/internal/quality/samples")
@RequiredArgsConstructor
public class InternalSampleController {

    private final SampleCaptureService sampleCaptureService;
    private final CandidateService candidateService;

    @Operation(summary = "页面已发布（内部）",
            description = "由 free-page 在发布后调用。发布是比 adoption 更强的信号："
                    + "adoption 只说明「我保存了」，发布说明「我认可它上线」")
    @PostMapping("/published")
    public R<?> published(@RequestBody Map<String, Object> body) {
        String pageId = body == null || body.get("pageId") == null
                ? null : String.valueOf(body.get("pageId"));
        return R.ok(sampleCaptureService.markPublished(pageId));
    }

    @Operation(summary = "题目被删除（内部）",
            description = "由 free-eval 在删题后调用，把对应候选退回待审。"
                    + "**没有这一步页面会被永久锁住**：候选仍是 accepted 且挂着已失效的 caseId，"
                    + "人想重新登记会被「已是一道题」挡住，而题库里其实已经没有那道题了")
    @PostMapping("/case-deleted")
    public R<?> caseDeleted(@RequestBody Map<String, Object> body) {
        String caseId = body == null || body.get("caseId") == null
                ? null : String.valueOf(body.get("caseId"));
        int changed = candidateService.unlinkCase(caseId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("caseId", caseId);
        result.put("unlinked", changed);
        return R.ok(result);
    }
}

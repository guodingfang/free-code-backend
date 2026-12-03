package com.free.ai.controller;

import com.free.ai.service.SampleCaptureService;
import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 协作样本：AI 初稿 → 人改完的最终版。
 * <p>
 * <b>它是整个「评测 + 自成长」的原料入口</b>。
 * 只有把这两版**成对**存下来，才能算出 diff；
 * 而 diff 是「不该有什么」（{@code forbiddenTypes}）的唯一来源 ——
 * 单个成功样本只能说明「有什么」。
 *
 * <h3>三条通道</h3>
 * <ol>
 *   <li><b>采纳上报自动采集</b>（主通道）：前端保存页面时带 {@code pageId}，
 *       {@code /api/ai/quality/adoption} 会顺带采集；</li>
 *   <li><b>发布回调</b>：{@code /internal/quality/samples/published}，
 *       由 free-page 在页面发布后调用，把样本标成"人认可上线"；</li>
 *   <li><b>手动登记</b>：手搭页面没有 AI 初稿，由人指定"这个页面是为这个需求做的"。</li>
 * </ol>
 */
@Tag(name = "AI 质量-协作样本",
        description = "AI 初稿 vs 人最终版的成对样本；评测与自成长共用的原料")
@RestController
@RequestMapping("/api/ai/quality/samples")
@RequiredArgsConstructor
public class AiQualitySampleController {

    private final SampleCaptureService sampleCaptureService;

    @Operation(summary = "手动登记一道考题来源",
            description = "body: {pageId, prompt, moduleId?}。"
                    + "接口会**自动反查该页面的 AI 生成记录**："
                    + "找到 → 按「初稿 → 人改后」比对，可派生完整断言（含 forbiddenTypes）；"
                    + "找不到 → 才算手搭页面，只能派生「要有什么」。"
                    + "返回的 mode（paired/manual）与 hasAiDraft 明确说明是哪种。"
                    + "**一个页面最多一道题**：已进题库的页面会被拒绝（1200 + blockedReason）")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/manual")
    public R<?> manual(@RequestBody Map<String, Object> body) {
        String pageId = body == null ? null : asText(body.get("pageId"));
        String prompt = body == null ? null : asText(body.get("prompt"));
        Long moduleId = body != null && body.get("moduleId") instanceof Number n
                ? n.longValue() : null;
        Map<String, Object> result = sampleCaptureService.registerManual(pageId, prompt, moduleId);
        if (Boolean.TRUE.equals(result.get("captured"))) {
            return R.ok(result);
        }
        // 「已进题库」不是参数错误，是业务拒绝 —— 必须把详情带回去，
        // 前端才能告诉人「它已经是 caseId=X 了」，而不是只看到一句 already_in_library。
        if ("already_in_library".equals(String.valueOf(result.get("reason")))) {
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR,
                    String.valueOf(result.get("blockedReason")), result);
        }
        return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR,
                String.valueOf(result.get("reason")));
    }

    @Operation(summary = "样本统计",
            description = "total / user / eval / manual / 各状态 / withAiDraft。"
                    + "withAiDraft 是关键：只有带初稿的样本才能派生 negative 断言")
    @RequirePerm("ai:eval:manage")
    @GetMapping("/stats")
    public R<?> stats() {
        return R.ok(sampleCaptureService.stats());
    }

    @Operation(summary = "样本列表",
            description = "按创建时间倒序。query: source（user/eval/manual）、"
                    + "status（observed/candidate/accepted/rejected）、limit。"
                    + "**每个样本都带 hasAiDraft** —— 它决定这条能不能派生"
                    + "「不要有什么」，是判断样本池「有没有料」的唯一判据")
    @RequirePerm("ai:eval:manage")
    @GetMapping("/list")
    public R<?> list(@RequestParam(required = false) String source,
                     @RequestParam(required = false) String status,
                     @RequestParam(defaultValue = "50") int limit) {
        List<Map<String, Object>> rows = sampleCaptureService.list(source, status, limit);
        return R.ok(Map.of("list", rows, "total", rows.size()));
    }

    private static String asText(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }
}

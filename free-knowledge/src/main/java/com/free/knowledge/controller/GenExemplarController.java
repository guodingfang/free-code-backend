package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.knowledge.model.document.GenExemplarDoc;
import com.free.knowledge.model.dto.ExemplarListDTO;
import com.free.knowledge.model.vo.ExemplarVO;
import com.free.knowledge.service.GenExemplarService;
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
 * 生成范例池（对外只读 + 运维操作）。
 * <p>
 * 这是「让生成质量随用量增长」的载体：每多一次零错生成，池子就多一条可被检索的范例。
 * 前端只需要看两件事：池子有多大（exemplarCount）、有没有范例在被真正命中（hitTotal）。
 */
@Tag(name = "生成范例池", description = "从零校验错误的历史产物里沉淀的 few-shot 语料")
@RestController
@RequestMapping("/api/knowledge/exemplars")
@RequiredArgsConstructor
public class GenExemplarController {

    private final GenExemplarService genExemplarService;

    @Operation(summary = "范例池概况",
            description = "exemplarCount 越多覆盖面越广；hitTotal 长期为 0 说明检索没命中过，"
                    + "需要检查需求描述与范例 prompt 的写法差异")
    @GetMapping("/stats")
    public R<?> stats() {
        return R.ok(genExemplarService.stats());
    }

    @Operation(summary = "按需求检索范例",
            description = "用于排查「这条需求会给模型看哪些范例」；无相关范例时返回空数组（宁空勿错）")
    @GetMapping("/search")
    public R<?> search(@RequestParam String prompt,
                       @RequestParam(required = false) Long moduleId,
                       @RequestParam(defaultValue = "3") int limit) {
        List<GenExemplarDoc> docs = genExemplarService.search(prompt, moduleId, limit);
        return R.ok(docs.stream().map(doc -> ExemplarVO.from(doc, false)).toList());
    }

    @Operation(summary = "范例池列表（分页）",
            description = "不传 prompt 的浏览入口：按需求原文 / 摘要关键词、模块、来源、启用状态过滤；"
                    + "返回每条的需求原文、摘要、来源、页面结构摘要（elementTypes/componentCount）、质量分、命中次数等；"
                    + "完整 PageSchema 见 /detail（列表不带，避免响应过大）")
    @PostMapping("/list")
    public R<?> list(@RequestBody(required = false) ExemplarListDTO dto) {
        return R.ok(genExemplarService.list(dto));
    }

    @Operation(summary = "范例详情（含完整 PageSchema）",
            description = "按 id 查看一条范例的完整内容；不存在返回 1100")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String id) {
        return R.ok(genExemplarService.detail(id));
    }

    @Operation(summary = "启用 / 下架范例",
            description = "自动挖掘难免混入不合适的样本（例如与需求不匹配的页面），"
                    + "下架后不再被检索命中，但数据保留可随时恢复")
    @RequirePerm("knowledge:ops:manage")
    @PostMapping("/set-enabled")
    public R<?> setEnabled(@RequestBody Map<String, Object> body) {
        String id = body == null ? null : String.valueOf(body.get("id"));
        boolean enabled = body == null || !"false".equals(String.valueOf(body.get("enabled")));
        if (id == null || id.isBlank() || "null".equals(id)) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "id 不能为空");
        }
        try {
            return R.ok(genExemplarService.setEnabled(id, enabled));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, e.getMessage());
        }
    }
}

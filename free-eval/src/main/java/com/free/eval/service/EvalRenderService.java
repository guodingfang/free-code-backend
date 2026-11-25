package com.free.eval.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * 应用烟测：把生成的 schema 真放进编辑器渲染一遍，看它到底能不能用。
 * <p>
 * 为什么必须有这一步：结构校验通过只说明"编译得过"。
 * 实测过太多反例 —— 标签页里多了一层不存在的 `Tab` 组件，校验全绿但页面内容是空白；
 * 图表绑了 apiId 却绑错字段，schema 合法但画不出来。
 * 「能渲染」这件事只有真跑一遍才知道，静态校验永远替代不了。
 * <p>
 * 原实现是 Node + 无头 Chrome（apply-smoke.mjs）。这里搬到 Java：
 * JDK 自带 WebSocket，CDP 就是"在 WebSocket 上发 JSON"，不需要引新依赖
 * （本仓 Maven 离线构建，能不加依赖就不加）。
 */
public interface EvalRenderService {

    /**
     * 渲染一个 schema。
     *
     * @param caseId 用例 id（用于截图命名）
     * @param schema PageSchema
     * @return {applicable, canvasCount, hardErrors[], hardExceptions[], known[], screenshotPath,
     *         bodyText, error}
     */
    Map<String, Object> renderOnce(String caseId, JsonNode schema);

    /** 批量渲染；{@code schemas} 为 caseId → schema */
    List<Map<String, Object>> renderAll(Map<String, JsonNode> schemas);
}

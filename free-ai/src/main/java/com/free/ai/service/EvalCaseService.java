package com.free.ai.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * 评测用例集（黄金集）的存取与版本管理。
 * <p>
 * 用例原本只是一份仓库里的 JSON，只有本地脚本会读 —— 前端看不到、改一次要改文件加提交。
 * 这里把它变成可查询、可版本化、可切换生效的数据。
 * <p>
 * 对外一律返回 {@code Map} 视图而不是 Mongo 文档实体：
 * 实体里的结构化字段是字符串（受 Spring Data 映射限制），直接返给前端会是转义后的 JSON 文本。
 */
public interface EvalCaseService {

    /** 当前生效的用例集实体；库里没有时返回 null */
    Map<String, Object> activeSetView();

    /** 版本列表（不含 samples，避免响应过大） */
    List<Map<String, Object>> versions();

    /**
     * 导入一份用例集（按 version 覆盖），可选择立即生效。
     *
     * @return 导入结果：version / sampleCount / active / created
     */
    Map<String, Object> importSet(JsonNode body, String username, boolean activate);

    /** 切换生效版本 */
    Map<String, Object> activate(String version, String username);

    /** 取某个版本（含 samples）的视图；不存在返回 null */
    Map<String, Object> byVersionView(String version);
}

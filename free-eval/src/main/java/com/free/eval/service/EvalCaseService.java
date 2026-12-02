package com.free.eval.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * 题库：版本元数据 + 题目（拆表后每题一个文档）。
 * <p>
 * 与旧接口的差别：不再操作 {@code samplesJson} 那一坨 JSON，而是按题目粒度增删改查。
 */
public interface EvalCaseService {

    /**
     * 当前生效题库的完整视图（题目已展开）。
     * <p>
     * 执行器靠它取样本；没有生效版本时返回 {@code {version:null, samples:[]}}，
     * 而不是抛错 —— "还没建题库"是一种正常状态。
     */
    Map<String, Object> activeSetView();

    /** 版本列表 */
    List<Map<String, Object>> versions();

    /** 某版本详情（含全部题目） */
    Map<String, Object> byVersionView(String version);

    /** 创建版本（不带题）；已存在则返回已有的 */
    Map<String, Object> createSet(String version, String purpose, String username, boolean activate);

    /** 切换生效版本 */
    Map<String, Object> activate(String version, String username);

    /** 题目列表（可按状态过滤） */
    List<Map<String, Object>> listCases(String version, String status);

    /** 单题详情 */
    Map<String, Object> caseDetail(String id);

    /**
     * 新增或更新一道题。
     * <p>
     * {@code sample} 形如 {@code {id?, name, category, scene, moduleId, prompt, expect,
     * expectNotes?, source?, provenance?}}。
     */
    Map<String, Object> upsertCase(String version, JsonNode sample, String username);

    /** 删除一道题 */
    Map<String, Object> deleteCase(String id, String username);

    /** 启用/禁用来一道题（禁用后不参与评测，但历史 run 仍能对上） */
    Map<String, Object> setCaseStatus(String id, String status, String username);
}

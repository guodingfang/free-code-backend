package com.free.ai.service;

import java.util.Map;

/**
 * 规则挖取：把"发生过很多次的错误"变成"一条可注入的短指令"。
 * <p>
 * 只做三件事：聚簇、写正文、按证据强度决定初始状态。
 * <b>不做</b>：不自由撰写正文（模板 + 契约真相）、不自动启用需要人判断的类别。
 */
public interface LessonMinerService {

    /**
     * 跑一轮挖取（幂等：同一条规则重复跑只刷新证据，不重置人工裁决）。
     *
     * @param days 观察窗口（天）；≤0 取配置默认值
     * @return {windowDays, created, refreshed, skipped, candidates}
     */
    Map<String, Object> mine(int days);
}

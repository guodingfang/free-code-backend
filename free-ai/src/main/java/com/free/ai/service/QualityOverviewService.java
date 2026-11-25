package com.free.ai.service;

import java.util.Map;

/**
 * 质量总览：一屏回答"现在到底行不行"。
 * <p>
 * 为什么单开一个接口而不是让前端拼：四个问题分属不同接口，
 * 前端拼会得到"四个请求各自 loading、各自失败"的碎片体验，
 * 而这一屏的意义恰恰是**先给结论**。聚合失败时宁可整体降级，也不要半屏空白。
 * <p>
 * 刻意不聚合跨服务数据（组件知识 / 范例池在 free-knowledge）：
 * 为一个展示指标引入内部 token 依赖，会让"看板挂了"变成"生成也挂了"的同类事故。
 * 那些卡片由前端各自拉、各自失败，不影响结论条。
 */
public interface QualityOverviewService {

    /**
     * @param days 线上指标窗口
     * @return {health, growth, eval, pending, trend}
     */
    Map<String, Object> overview(int days);
}

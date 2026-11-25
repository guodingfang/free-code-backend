package com.free.ai.service.impl;

import com.free.ai.model.document.AiQualitySuggestion;
import com.free.ai.repository.AiQualitySuggestionRepository;
import com.free.ai.service.EvalAlertService;
import com.free.ai.service.EvalCaseService;
import com.free.ai.service.EvalDriftService;
import com.free.ai.service.EvalGrowthService;
import com.free.ai.service.EvalRunTaskService;
import com.free.ai.service.QualityOverviewService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 质量总览实现。
 * <p>
 * 设计上把「结论」放在最前面：先给一句"能不能下结论"，再给三个数字。
 * 现在的页面反过来——先摆 5 张卡，用户得自己判断这些数靠不靠谱。
 * <p>
 * 每一项都用 try-catch 单独兜底：总览是聚合视图，任何一个数据源出错
 * 都不该让整屏变白，而是那一格显示"取不到"。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QualityOverviewServiceImpl implements QualityOverviewService {

    /** 样本量门槛：低于它趋势没有统计意义，页面要明确写"仅供参考" */
    private static final int MIN_SAMPLES = 30;

    /** 结构合法率门槛：低于它总分直接标红 */
    private static final double MIN_STRUCTURE_RATE = 0.95;

    private final EvalGrowthService evalGrowthService;
    private final EvalDriftService evalDriftService;
    private final EvalCaseService evalCaseService;
    private final EvalAlertService evalAlertService;
    private final EvalRunTaskService evalRunTaskService;
    private final AiQualitySuggestionRepository suggestionRepository;

    @Override
    public Map<String, Object> overview(int days) {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> growth = growthOf(days);
        Map<String, Object> evaluation = evalOf();
        Map<String, Object> pending = pendingOf();
        result.put("growth", growth);
        result.put("eval", evaluation);
        result.put("pending", pending);
        result.put("trend", trendOf(days));
        result.put("health", healthOf(growth, evaluation));
        return result;
    }

    // ------------------------------------------------------------------ 数据块

    private Map<String, Object> growthOf(int days) {
        try {
            Map<String, Object> summary = evalGrowthService.summary(days, "page_", false);
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("windowDays", summary.get("windowDays"));
            view.put("sampleCount", summary.get("sampleCount"));
            view.put("successCount", summary.get("successCount"));
            view.put("successRate", summary.get("successRate"));
            view.put("firstPassRate", summary.get("firstPassRate"));
            view.put("adoption", summary.get("adoption"));
            view.put("attribution", summary.get("attribution"));
            view.put("knowledge", summary.get("knowledge"));
            // structureRate 是 errorFreeRate 的语义化别名（同值）：
            // "零错率"容易被读成"请求成功率"，而它度量的是"结构合法"。
            // 两个名字都给，前端不必为改名做一次性迁移。
            view.put("structureRate", summary.get("structureRate"));
            view.put("errorFreeRate", summary.get("errorFreeRate"));
            view.put("since", summary.get("since"));
            view.put("fingerprint", summary.get("fingerprint"));
            view.put("fingerprintChanged", summary.get("fingerprintChanged"));
            return view;
        } catch (RuntimeException e) {
            log.warn("总览读取线上指标失败: {}", e.getMessage());
            return Map.of("unavailable", true, "reason", "读取线上指标失败");
        }
    }

    private Map<String, Object> evalOf() {
        Map<String, Object> view = new LinkedHashMap<>();
        try {
            Map<String, Object> latest = evalDriftService.latest();
            if (latest == null) {
                view.put("hasRun", false);
                view.put("hint", evalDriftService.status().get("hint"));
            } else {
                view.put("hasRun", true);
                view.put("runId", latest.get("runId"));
                view.put("generatedAt", latest.get("generatedAt"));
                view.put("schemaRate", latest.get("schemaRate"));
                view.put("applyRate", latest.get("applyRate"));
                // 判断"烟测到底跑没跑"必须用这个布尔：applyTotal=0 时 applyRate 仍是 0，
                // 直接拿 0 去渲染会被读成"测了 11 条全失败"。
                view.put("applyAvailable", latest.get("applyAvailable"));
                view.put("applyTotal", latest.get("applyTotal"));
                view.put("gatePassed", latest.get("gatePassed"));
                view.put("totalCases", latest.get("totalCases"));
                view.put("driftCases", latest.get("driftCases"));
                view.put("breaking", latest.get("breaking"));
                view.put("knownBreaking", latest.get("knownBreaking"));
                view.put("driftMissing", latest.get("driftMissing"));
                // 覆盖度：本次跑了几条 / 题库几条。没有它，"11/11" 和 "1/11" 看起来一样
                Integer caseCount = activeCaseCount();
                view.put("caseSetSize", caseCount);
                int total = latest.get("totalCases") instanceof Number n ? n.intValue() : 0;
                view.put("coverage", caseCount == null || caseCount <= 0
                        ? null : Math.round(total * 10000f / caseCount) / 10000d);
            }
        } catch (RuntimeException e) {
            log.warn("总览读取评测结果失败: {}", e.getMessage());
            view.put("unavailable", true);
        }
        try {
            view.put("alert", evalAlertService.config());
        } catch (RuntimeException e) {
            view.put("alert", Map.of("enabled", false, "configured", false));
        }
        return view;
    }

    private Map<String, Object> pendingOf() {
        Map<String, Object> view = new LinkedHashMap<>();
        try {
            long pendingCount = suggestionRepository.countByStatus(AiQualitySuggestion.STATUS_PENDING);
            view.put("suggestions", pendingCount);
        } catch (RuntimeException e) {
            view.put("suggestions", null);
        }
        try {
            List<Map<String, Object>> tasks = evalRunTaskService.recent(3);
            view.put("recentTasks", tasks);
            // 有排队/运行中的任务时，页面要能显示进度而不是让人反复点
            Map<String, Object> activeTask = null;
            for (Map<String, Object> task : tasks) {
                String status = String.valueOf(task.get("status"));
                if ("queued".equals(status) || "running".equals(status)) {
                    activeTask = task;
                    break;
                }
            }
            view.put("activeTask", activeTask);
        } catch (RuntimeException e) {
            view.put("recentTasks", List.of());
            view.put("activeTask", null);
        }
        return view;
    }

    private List<Map<String, Object>> trendOf(int days) {
        try {
            Map<String, Object> trend = evalGrowthService.trend(days, "page_", false);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> points = (List<Map<String, Object>>) trend.get("points");
            return points == null ? List.of() : points;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    // ------------------------------------------------------------------ 结论

    /**
     * 健康度判定。
     * <p>
     * 三档而不是"打分"：分数会被游戏化，而"能不能下结论/有没有不达标"是事实判断。
     * 判定顺序也刻意从"数据够不够"开始——样本不足时任何红绿都是在骗人。
     */
    private Map<String, Object> healthOf(Map<String, Object> growth, Map<String, Object> evaluation) {
        List<Map<String, Object>> issues = new ArrayList<>();
        int samples = number(growth.get("sampleCount"));
        Double structureRate = decimal(growth.get("structureRate"));

        if (Boolean.TRUE.equals(growth.get("unavailable"))) {
            issues.add(issue("data", "warn", "线上指标读取失败，结论不可用"));
        } else if (samples < MIN_SAMPLES) {
            issues.add(issue("sample", "warn",
                    "窗口内只有 " + samples + " 次生成，趋势仅供参考（少于 " + MIN_SAMPLES + " 次）"));
        }

        if (structureRate != null && structureRate < MIN_STRUCTURE_RATE) {
            issues.add(issue("structure", "bad",
                    "结构合法率 " + Math.round(structureRate * 1000) / 10d + "% 低于门槛 "
                            + Math.round(MIN_STRUCTURE_RATE * 1000) / 10d + "%"));
        }

        if (Boolean.TRUE.equals(evaluation.get("hasRun"))) {
            if (Boolean.FALSE.equals(evaluation.get("gatePassed"))) {
                issues.add(issue("gate", "bad", "最近一次评测未通过发布门槛"));
            }
            Object coverage = evaluation.get("coverage");
            if (coverage instanceof Number n && n.doubleValue() < 1d) {
                issues.add(issue("coverage", "warn",
                        "最近一次评测只覆盖 " + Math.round(n.doubleValue() * 100) + "% 的用例"));
            }
        } else if (!Boolean.TRUE.equals(evaluation.get("unavailable"))) {
            issues.add(issue("eval", "warn", "还没有任何评测，离线结论缺失"));
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> alert = evaluation.get("alert") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();
        if (!Boolean.TRUE.equals(alert.get("enabled"))) {
            issues.add(issue("alert", "warn", "评测告警未启用，退化不会主动通知"));
        } else if (!Boolean.TRUE.equals(alert.get("configured"))) {
            issues.add(issue("alert", "warn", "评测告警已启用但未配置通知通道"));
        }

        boolean anyBad = issues.stream().anyMatch(item -> "bad".equals(item.get("level")));
        boolean anyWarn = issues.stream().anyMatch(item -> "warn".equals(item.get("level")));
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("level", anyBad ? "bad" : anyWarn ? "warn" : "good");
        health.put("label", anyBad ? "不健康" : anyWarn ? "需要关注" : "健康");
        health.put("issues", issues);
        // 一句话结论：页面第一行直接显示它，不需要人读三个数字自己判断
        health.put("summary", anyBad ? "有指标未达标，先看下方问题项"
                : anyWarn ? "没有硬性问题，但有需要关注的地方"
                : "线上与离线都没有发现退化");
        return health;
    }

    // ------------------------------------------------------------------ 工具

    private Integer activeCaseCount() {
        try {
            Map<String, Object> active = evalCaseService.activeSetView();
            if (active != null && active.get("samples") instanceof com.fasterxml.jackson.databind.JsonNode n) {
                return n.size();
            }
        } catch (RuntimeException e) {
            log.debug("读取用例集条数失败: {}", e.getMessage());
        }
        return null;
    }

    private static Map<String, Object> issue(String key, String level, String message) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("level", level);
        item.put("message", message);
        return item;
    }

    private static int number(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    private static Double decimal(Object value) {
        return value instanceof Number n ? n.doubleValue() : null;
    }
}

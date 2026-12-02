package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.eval.EvalRemoteClient;
import com.free.ai.model.document.AiQualityCandidate;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.service.EvalGrowthService;
import com.free.ai.service.QualityOverviewService;
import com.free.ai.support.EvalCheckAttribution;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 质量总览实现。
 * <p>
 * 设计上把「结论」放在最前面：先给一句"能不能下结论"，再给三个数字。
 * <p>
 * 每一项都用 try-catch 单独兜底：总览是聚合视图，任何一个数据源出错
 * 都不该让整屏变白，而是那一格显示"取不到"。
 * <p>
 * ⚠️ 评测侧的三个数据块（最近一次评测 / 用例数 / 任务进度）**全部来自 free-eval 的
 * HTTP 只读接口**，不读库。原因见 {@link EvalRemoteClient} 的注释：
 * free-ai 里曾留着一份读 `free_ai` 库的实现，而数据已迁到 `free_eval`，
 * 那份代码读出来永远是空 —— 「代码在、数据不在」会让界面显示 0 条用例，
 * 看起来像题库被清空了。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QualityOverviewServiceImpl implements QualityOverviewService {

    /** 样本量门槛：低于它趋势没有统计意义，页面要明确写"仅供参考" */
    private static final int MIN_SAMPLES = 30;

    /**
     * 结构合法率门槛：低于它总分直接标红。
     * <p>
     * ⚠️ 这条**暂时只能留在代码里**：`ai_eval_policy` 没有结构合法率门槛字段，
     * 只有可用率门槛 `minUsableRate`。要不要也把它迁进库，是一个独立决定
     * （需要先确认这个 0.95 是谁定的、依据是什么）。
     */
    private static final double MIN_STRUCTURE_RATE = 0.95;

    /**
     * 可用率门槛的**兜底值**：仅在判据（库）读不到时使用。
     * <p>
     * 为什么要兜底而不是直接报错：总览是首屏聚合视图，评测服务短暂不可用时
     * 应该继续显示线上指标，而不是整块变成错误。
     * <p>
     * ⚠️ **真实来源是 `ai_eval_policy.minUsableRate`**（见 {@link #usableThreshold()}）。
     * 这里原先写死 0.8，而库里配的是 0.9 —— 两个数值不一致，
     * 等于"页面说健康、策略说要报警"，而且改库里的值对判定毫无影响。
     * 已改为优先读库；这个常量只在读不到时兜底。
     */
    private static final double FALLBACK_MIN_USABLE_RATE = 0.8;

    private final EvalGrowthService evalGrowthService;
    private final EvalRemoteClient evalRemoteClient;
    private final AiQualityItemRepository itemRepository;
    /** 人工改动幅度来自协作样本 */
    private final com.free.ai.repository.AiGenSampleRepository sampleRepository;
    /** 待审候选题数（与规则项是两条通道，必须分开统计） */
    private final com.free.ai.repository.AiQualityCandidateRepository candidateRepository;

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
            // 人工改动幅度：人拿到 AI 初稿后改了多少（结构改动的绝对量）
            view.put("aiEditMagnitude", aiEditMagnitudeOf(days));
            return view;
        } catch (RuntimeException e) {
            log.warn("总览读取线上指标失败: {}", e.getMessage());
            return Map.of("unavailable", true, "reason", "读取线上指标失败");
        }
    }

    /**
     * 人工改动幅度：人拿到 AI 初稿后改了多少。
     * <p>
     * <b>它回答的问题与评测通过率不同，不能互相替代</b>：
     * <ul>
     *   <li>改动幅度小 ≠ 通过率高（人可能懒得改，直接存了）；</li>
     *   <li>改动幅度大 ≠ 通过率低（人可能在需求之外做扩展）。</li>
     * </ul>
     * 用它必须带上这两句，否则会被当成"另一个通过率"来读。
     *
     * <h3>为什么用中位数而不是平均</h3>
     * 改动幅度是长尾分布：多数是 1–3 处小改，偶尔一次"整页重做"能到 40+。
     * 平均值会被那几次重做拉高，看起来"人总在大改"，实际不是。
     *
     * <h3>只统计配对可信的样本</h3>
     * {@code pairingOk=false} 的样本 diff 本身就是错的（配错了页面），
     * 混进来会把中位数污染成噪声。
     *
     * @return {@code {median, p90, samples, note}}；没有样本时 {@code samples=0} 且 median 为 null
     */
    private Map<String, Object> aiEditMagnitudeOf(int days) {
        Map<String, Object> view = new LinkedHashMap<>();
        try {
            int window = Math.max(1, Math.min(days <= 0 ? 7 : days, 180));
            List<com.free.ai.model.document.AiGenSample> samples = sampleRepository
                    .findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(
                            LocalDateTime.now().minusDays(window));
            List<Integer> magnitudes = new ArrayList<>();
            int skipped = 0;
            for (com.free.ai.model.document.AiGenSample sample : samples) {
                // 三类必须排除，各自的原因不同：
                //   1. 评测样本：跑固定题库，改动幅度反映不了真实使用；
                //   2. pairingOk=false：diff 本身是把两个无关页面比出来的，是噪声；
                //   3. **没有 AI 初稿的手工登记样本**：它压根没有 diff，magnitude 恒 0。
                //      把它们算进来会把中位数直接拉成 0 —— 显示成「人几乎没改」，
                //      而真相是「这些样本根本没有可比对象」。实测踩到过：
                //      2 条手工样本把 median 压成 0，看起来像模型已经很准了。
                if (!sample.isPairingOk()
                        || com.free.ai.model.document.AiGenSample.SOURCE_EVAL
                        .equals(sample.getSource())
                        || !org.springframework.util.StringUtils.hasText(sample.getAiFactsJson())) {
                    skipped++;
                    continue;
                }
                magnitudes.add(sample.getMagnitude());
            }
            view.put("samples", magnitudes.size());
            view.put("skipped", skipped);
            if (magnitudes.isEmpty()) {
                view.put("median", null);
                view.put("p90", null);
                // 说清"为什么没有"：只有人改过 AI 初稿的样本才算得出来。
                // 手工登记的页面永远进不了这个指标，这是逻辑决定的，不是采集失败。
                view.put("note", "窗口内没有可比对的样本（需要「AI 生成 → 人改 → 保存并带上 pageId」；"
                        + "手工登记的页面没有初稿，不参与本指标）");
                return view;
            }
            java.util.Collections.sort(magnitudes);
            view.put("median", magnitudes.get(magnitudes.size() / 2));
            // p90：让人看到"最糟的那一档有多糟"，中位数单独看会掩盖长尾
            int p90Index = Math.min(magnitudes.size() - 1,
                    (int) Math.ceil(magnitudes.size() * 0.9) - 1);
            view.put("p90", magnitudes.get(Math.max(0, p90Index)));
            return view;
        } catch (RuntimeException e) {
            log.debug("读取人工改动幅度失败: {}", e.getMessage());
            view.put("samples", 0);
            view.put("median", null);
            view.put("p90", null);
            view.put("note", "读取失败: " + e.getMessage());
            return view;
        }
    }

    /**
     * 评测段：来自 free-eval 的**可用率回归**。
     * <p>
     * 口径与旧的「结构漂移」不同，这里刻意用新名字（`usableRate` / `regressed`），
     * 不再暴露 `schemaRate` / `breaking` 这类漂移时代的字段：
     * 它们衡量的是「结构快照变没变」，而接口/字段的增减不该决定页面能不能用。
     * 保留旧字段名会让人以为还是同一套结论。
     */
    private Map<String, Object> evalOf() {
        Map<String, Object> view = new LinkedHashMap<>();
        JsonNode body = evalRemoteClient.regressionLatest();
        if (body == null) {
            // 评测服务不可达 ≠ 没有评测。两者要分开：前者是「取不到」，后者是「还没跑过」
            view.put("unavailable", true);
            view.put("reason", "评测服务不可达");
            return view;
        }
        JsonNode data = body.path("data");
        JsonNode latest = data.path("latest");
        boolean hasRun = !latest.isMissingNode() && !latest.isNull() && latest.hasNonNull("runId");
        view.put("hasRun", hasRun);
        if (!hasRun) {
            view.put("caseSetSize", evalRemoteClient.activeCaseCount());
            return view;
        }

        view.put("runId", latest.path("runId").asText(null));
        view.put("generatedAt", latest.path("generatedAt").asText(null));
        view.put("totalCases", latest.path("totalCases").asInt(0));
        view.put("usable", latest.path("usable").isNull() ? null : latest.path("usable").asInt());
        // usableRate 为 null 表示这次 run 是旧口径（没有 usable 字段），
        // 不能当成 0 —— 0 会被画成"可用率暴跌"
        view.put("usableRate", latest.path("usableRate").isNull() ? null : latest.path("usableRate").asDouble());
        view.put("schemaValid", latest.path("schemaValid").asInt(0));
        view.put("metricVersion", latest.path("metricVersion").asInt(1));
        view.put("renderInconclusive", latest.path("renderInconclusive").asInt(0));
        // 需求符合率：唯一回答"准不准"的数字。
        // 与 usableRate 并列展示，是因为它们回答的问题不同：
        //   usableRate  = 页面能不能打开（9 条硬检查）
        //   requirementRate = 有没有按需求做（expect 派生的全部断言）
        // 实测反例：P2-G01 丢了 10 条预期，usable 仍然 true。
        view.put("requirementRate", latest.path("requirementRate").isNull() ? null
                : latest.path("requirementRate").asDouble());
        view.put("requirementTotal", latest.path("requirementTotal").isNull() ? null
                : latest.path("requirementTotal").asInt());
        // 退步用例是最该被看见的一条：上次可用、这次不可用
        view.put("regressed", textList(data.path("regressed")));
        view.put("fixed", textList(data.path("fixed")));
        view.put("delta", data.path("delta").isNull() ? null : data.path("delta").asDouble());
        // 口径变了比率不可比，前端要断线而不是画成下跌
        view.put("crossMetricVersion", data.path("crossMetricVersion").asBoolean(false));
        view.put("note", data.path("note").asText(null));

        // 覆盖度：本次跑了几条 / 题库几条。没有它，"11/11" 和 "1/11" 看起来一样
        Integer caseCount = evalRemoteClient.activeCaseCount();
        view.put("caseSetSize", caseCount);
        int total = latest.path("totalCases").asInt(0);
        view.put("coverage", caseCount == null || caseCount <= 0
                ? null : Math.round(total * 10000f / caseCount) / 10000d);

        // 离线失败归因：把「哪些用例没过」翻译成「该往哪个方向改」。
        // 与线上归因（GenMetricAttribution）桶名一致，才能放进同一张图。
        // 取不到就省略该字段 —— 空对象会被画成「零失败」，那是错误结论。
        JsonNode cases = evalRemoteClient.runCases(latest.path("runId").asText(null));
        if (cases != null) {
            view.put("attribution", EvalCheckAttribution.aggregate(cases));
        }
        return view;
    }

    private static List<String> textList(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                String text = item.asText(null);
                if (text != null && !text.isBlank()) {
                    values.add(text);
                }
            }
        }
        return values;
    }

    private Map<String, Object> pendingOf() {
        Map<String, Object> view = new LinkedHashMap<>();
        // 「待处理」现在只有一条通道：items 的 pending。
        // 建议队列已删除（2026-12-01）—— 它的四个桶里三个 30 天内命中 0 次，
        // 唯一有数据的 structure 桶已被 ItemMiner 用具体签名挖成可直接注入的规则。
        try {
            view.put("items", itemRepository.countByStatus(AiQualityItem.STATUS_PENDING));
        } catch (RuntimeException e) {
            // null 而不是 0：「取不到」与「真的是 0 条」必须能分开，
            // 否则服务异常时总览会显示「待处理 0」，看起来一切正常。
            view.put("items", null);
        }
        // 待审候选题：与 items 是**两条完全不同的通道**，必须分开给。
        // 前端曾在提示里把两者混成一句，人点了「汇入自成长」看不到东西就来问。
        // 放在总览里还有一个用处：候选题的入口在评测页，总览这边也能看到"有 N 条在等"。
        try {
            view.put("candidates", candidateRepository.countByStatus(
                    AiQualityCandidate.STATUS_CANDIDATE));
        } catch (RuntimeException e) {
            view.put("candidates", null);
        }
        try {
            List<Map<String, Object>> tasks = evalRemoteClient.recentTasks(3);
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
     * <p>
     * 评测侧的判据换成了**可用率回归**：看「有没有退步用例」，而不是「结构快照变没变」。
     * 接口/字段的增减不算退化 —— 那是实现选择，用户感知不到。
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

        if (Boolean.TRUE.equals(evaluation.get("unavailable"))) {
            issues.add(issue("eval", "warn", "评测服务不可达，离线结论缺失"));
        } else if (Boolean.TRUE.equals(evaluation.get("hasRun"))) {
            // 退步用例是最该被看见的：上次可用、这次不可用
            Object regressed = evaluation.get("regressed");
            if (regressed instanceof List<?> list && !list.isEmpty()) {
                issues.add(issue("regressed", "bad",
                        "最近一次评测有 " + list.size() + " 条用例退步：" + joinIds(list)));
            }
            Double usableRate = decimal(evaluation.get("usableRate"));
            // 门槛从判据（库）读，读不到才用兜底常量 —— 见 FALLBACK_MIN_USABLE_RATE 的说明
            double threshold = usableThreshold();
            if (usableRate != null && usableRate < threshold) {
                issues.add(issue("usable", "bad",
                        "可用率 " + Math.round(usableRate * 1000) / 10d + "% 低于门槛 "
                                + Math.round(threshold * 1000) / 10d + "%"));
            }
            Object coverage = evaluation.get("coverage");
            if (coverage instanceof Number n && n.doubleValue() < 1d) {
                issues.add(issue("coverage", "warn",
                        "最近一次评测只覆盖 " + Math.round(n.doubleValue() * 100) + "% 的用例"));
            }
            if (Boolean.TRUE.equals(evaluation.get("crossMetricVersion"))) {
                // 口径变了比率不可比：不报警，但必须说清楚，否则会被读成"暴跌"
                issues.add(issue("metric", "warn", "相邻两次评测口径不同，比率不可直接比较"));
            }
        } else {
            issues.add(issue("eval", "warn", "还没有任何评测，离线结论缺失"));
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

    private static String joinIds(List<?> ids) {
        int limit = Math.min(ids.size(), 5);
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                builder.append('、');
            }
            builder.append(ids.get(i));
        }
        if (ids.size() > limit) {
            builder.append(" 等");
        }
        return builder.toString();
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 可用率门槛：优先读判据（`ai_eval_policy.minUsableRate`），读不到才兜底。
     * <p>
     * 每次都远程读一次是有意的：总览每屏只调 1 次、端点很轻，
     * 而缓存会让"改了判据但页面还是旧门槛"变得难以察觉 ——
     * 这正是这个字段原先失效的原因（写死在代码里，改库无感）。
     * 真要省这次调用，应该先把门槛挪到 free-ai 自己的配置里，
     * 而不是在这里加一层缓存掩盖问题。
     */
    private double usableThreshold() {
        try {
            JsonNode policy = evalRemoteClient.activePolicy();
            if (policy != null && policy.hasNonNull("minUsableRate")) {
                double value = policy.path("minUsableRate").asDouble(FALLBACK_MIN_USABLE_RATE);
                // 兜一层范围校验：判据被人写成 9 或 90（百分数写法）时，
                // 直接用会让所有评测都"不达标"，这比门槛略偏更糟。
                if (value > 0 && value <= 1) {
                    return value;
                }
                log.warn("判据里的 minUsableRate={} 不在 (0,1] 区间，改用兜底值 {}", value,
                        FALLBACK_MIN_USABLE_RATE);
            }
        } catch (RuntimeException e) {
            log.debug("读取判据门槛失败，使用兜底值: {}", e.getMessage());
        }
        return FALLBACK_MIN_USABLE_RATE;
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

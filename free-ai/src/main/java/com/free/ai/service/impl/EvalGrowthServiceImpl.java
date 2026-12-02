package com.free.ai.service.impl;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.service.EvalGrowthService;
import com.free.ai.support.GenMetricAttribution;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 成长指标：从 {@code ai_gen_metrics} 聚合。
 * <p>
 * 设计取舍：
 * <ul>
 *   <li><b>不做增量缓存</b>：窗口内最多几千条轻量文档，全量拉回来内存计算最简单，
 *       也避免「缓存与真实数据不一致」导致的错误结论。真到十万级再加预聚合。</li>
 *   <li><b>fingerprintHash 变化必须被看见</b>：趋势里每天带指纹，
 *       前端在变化处断线。否则换模型 / 改 prompt 会被画成同一条曲线。</li>
 *   <li><b>失败样本必须进分母</b>：见 {@link #summary} 的口径说明。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalGrowthServiceImpl implements EvalGrowthService {

    /** 「类型错误」类警告：属性用错导致渲染失败，是当前最主要的劣化来源 */
    private static final String PROP_TYPE = "PROP_TYPE";

    /**
     * 每日自检写入的 marker 场景码。
     * <p>
     * 它与真实生成混在同一集合里，但**不是生成**：聚合时必须排除，
     * 否则每个开自检的日子都会多一条「零错误样本」，把零错率抬高。
     * <p>
     * 有了 {@code outcome}/{@code source} 之后这条仍保留 —— 老数据没有新字段，
     * 按场景码排除是唯一能兼容历史的方式。
     */
    static final String SELF_CHECK_SCENE = "eval_daily_selfcheck";

    /** {@code outcomes} 里恒定存在的五个键（顺序即前端图例顺序） */
    public static final List<String> OUTCOMES = List.of(
            AiGenMetric.OUTCOME_SUCCESS,
            AiGenMetric.OUTCOME_TIMEOUT,
            AiGenMetric.OUTCOME_EMPTY,
            AiGenMetric.OUTCOME_ERROR,
            AiGenMetric.OUTCOME_CANCELLED);
    private static final int MAX_WINDOW_DAYS = 180;

    private final AiGenMetricRepository repository;
    /** 用来回答「这条高频问题是否已有规则项」 */
    private final com.free.ai.repository.AiQualityItemRepository itemRepository;

    @Override
    public void record(AiGenMetric metric) {
        if (metric == null) {
            return;
        }
        try {
            if (metric.getCreatedAt() == null) {
                metric.setCreatedAt(LocalDateTime.now());
            }
            if (metric.getOutcome() == null) {
                metric.setOutcome(AiGenMetric.OUTCOME_SUCCESS);
            }
            if (metric.getSource() == null) {
                metric.setSource(AiGenMetric.SOURCE_USER);
            }
            repository.save(metric);
        } catch (RuntimeException e) {
            // 埋点失败绝不能影响生成主流程
            log.warn("生成指标写入失败 scene={}: {}", metric.getScene(), e.getMessage());
        }
    }

    @Override
    public Map<String, Object> summary(int days, String scene, boolean includeEval) {
        int window = clampDays(days);
        LocalDateTime since = LocalDateTime.now().minusDays(window);
        List<AiGenMetric> rows = safeQuery(since, scene, includeEval);

        int attempts = rows.size();
        int success = 0;
        int errorFree = 0;
        int propTypeHits = 0;
        int totalWarnings = 0;
        int samplesWithWarning = 0;
        int totalRepairs = 0;
        int firstPass = 0;
        // 五个 outcome 键**必须全部预置为 0**：前端要画失败构成图，
        // 缺键会让图表塌陷（某一天没有超时，不代表那个柱子应该消失）。
        Map<String, Integer> outcomes = new LinkedHashMap<>();
        for (String outcome : OUTCOMES) {
            outcomes.put(outcome, 0);
        }
        for (AiGenMetric row : rows) {
            String outcome = outcomeOf(row);
            outcomes.merge(outcome, 1, Integer::sum);
            if (!AiGenMetric.OUTCOME_SUCCESS.equals(outcome)) {
                // 失败样本没有校验结果，不能进零错率的分母：
                // 把「没校验」当成「零错误」正是老口径最大的失真源。
                continue;
            }
            success++;
            int repairs = Math.max(0, row.getRepairRounds());
            if (row.getErrorCount() <= 0) {
                errorFree++;
            }
            if (repairs == 0 && !row.isParseRepaired()) {
                firstPass++;
            }
            totalWarnings += Math.max(0, row.getWarningCount());
            if (row.getWarningCount() > 0) {
                samplesWithWarning++;
            }
            totalRepairs += repairs;
            if (containsCode(row.getWarningCodes(), PROP_TYPE)
                    || containsCode(row.getErrorCodes(), PROP_TYPE)) {
                propTypeHits++;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowDays", window);
        result.put("scene", scene == null || scene.isBlank() ? null : scene);
        result.put("includeEval", includeEval);
        // 样本数 = 生成**尝试数**（含失败）。前端要把它读成「一共生成了多少次」，
        // 而不是「成功了多少次」——后者是 successCount。
        result.put("sampleCount", attempts);
        result.put("successCount", success);
        result.put("failureCount", attempts - success);
        result.put("since", since);
        result.put("outcomes", outcomes);
        // 归因：把"失败"路由到具体的责任方（结构/契约/需求/资源/超时/随机）
        result.put("attribution", GenMetricAttribution.aggregate(rows));
        result.put("adoption", adoptionOf(rows, success));
        // 知识传导链**恒定存在**，个别值为 null（样本不足）；不整块缺键。
        // 缺键会让前端写 `res.knowledge.x` 直接抛错，而"没有数据"应该是可渲染的状态。
        result.put("knowledge", knowledgeUplift(rows));
        if (attempts == 0) {
            // 空数据不是错误：前端据此显示空态，而不是重试
            result.put("successRate", null);
            result.put("errorFreeRate", null);
            result.put("structureRate", null);
            result.put("firstPassRate", null);
            result.put("avgWarnings", null);
            result.put("warningRate", null);
            result.put("propTypeRate", null);
            result.put("avgRepairRounds", null);
            result.put("fingerprintChanged", false);
            result.put("fingerprint", null);
            return result;
        }

        // 成功率的分母是尝试数：这是用户体感最直接的指标（"点十次有几次拿到东西"）
        result.put("successRate", ratio(success, attempts));
        if (success == 0) {
            // 有尝试但全部失败：比率类字段给 null，避免画出「零错率 0%」这种误导
            result.put("errorFreeRate", null);
            result.put("structureRate", null);
            result.put("firstPassRate", null);
            result.put("avgWarnings", null);
            result.put("warningRate", null);
            result.put("propTypeRate", null);
            result.put("avgRepairRounds", null);
        } else {
            // 以下比率的**分母都是成功样本**，语义统一为「拿到的结果里有多少是干净的」
            result.put("errorFreeRate", ratio(errorFree, success));
            // structureRate 是 errorFreeRate 的**语义化别名**，不是另一个指标：
            // "零错率"这个叫法容易被理解成"请求成功率"，而它实际度量的是"结构合法"。
            // 两个名字都给，是为了兼容既有前端又不逼前端做一次性重命名。
            result.put("structureRate", ratio(errorFree, success));
            result.put("firstPassRate", ratio(firstPass, success));
            result.put("avgWarnings", round((double) totalWarnings / success));
            // 警示率：成功样本里「至少有一条 warning」的占比。
            // 与 avgWarnings 回答的是两个问题：
            //   avgWarnings  = 平均每条几个警告（会被"少数样本一堆警告"拉高）
            //   warningRate  = 有多少条带着警告（契约类问题全在这里，此前完全没有曝光）
            result.put("warningRate", ratio(samplesWithWarning, success));
            result.put("propTypeRate", ratio(propTypeHits, success));
            result.put("avgRepairRounds", round((double) totalRepairs / success));
            // 「具体哪些属性总出错」：按 码+路径 聚合，取前 10。
            // 没有它，统计只能告诉你「有 PROP_TYPE 问题」，说不出改哪里。
            result.put("topIssuePaths", topIssuePaths(rows, 10));
        // 稳定签名版：类型 + 属性路径，能直接对上 ai_quality_items.dedupKey，
        // 所以每条都能告诉你「有没有被规则覆盖」。前端应优先用它渲染按钮状态。
        result.put("topIssueSignatures", topIssueSignatures(rows, 10));
        }
        // 指纹取「主指纹」而不是"最后一条"：同一天里通常混着多个场景
        // （page_generate / page_modify / page_generate_from_plan），
        // 取最后一条等于让"当天最后跑的是哪个场景"决定这一天的指纹 ——
        // 结果是每天指纹都不同，趋势图被迫每天切段，画出来只剩孤立的点。
        Condition condition = dominantCondition(rows);
        result.put("fingerprint", condition.fingerprint());
        // 「条件变过」只按**每天的指纹**比较，不按每一行：
        // 按行比几乎永远为 true（一天里就有 9 个不同指纹），
        // 于是这句提示天天出现，人就会学会忽略它。
        result.put("fingerprintChanged", dominantTrail(rows).size() > 1);
        // 单独给出：「窗口内存在混合了多个指纹的日期」。
        // 与上面是两个信号 —— 前者是"跨天条件变了"，后者是"某天内部就不统一"。
        result.put("mixedCondition", mixedAnyDay(rows));
        return result;
    }

    @Override
    public Map<String, Object> trend(int days, String scene, boolean includeEval) {
        int window = clampDays(days);
        LocalDateTime since = LocalDateTime.now().minusDays(window);
        List<AiGenMetric> rows = safeQuery(since, scene, includeEval);

        // 按天聚合；TreeMap 保证日期正序，前端可直接画折线
        Map<LocalDate, List<AiGenMetric>> byDay = new TreeMap<>();
        for (AiGenMetric row : rows) {
            LocalDate day = row.getCreatedAt() == null
                    ? LocalDate.now() : row.getCreatedAt().toLocalDate();
            byDay.computeIfAbsent(day, key -> new ArrayList<>()).add(row);
        }

        List<Map<String, Object>> points = new ArrayList<>();
        for (Map.Entry<LocalDate, List<AiGenMetric>> entry : byDay.entrySet()) {
            List<AiGenMetric> dayRows = entry.getValue();
            int success = 0;
            int errorFree = 0;
            int propTypeHits = 0;
            int totalWarnings = 0;
            int samplesWithWarning = 0;
            int firstPass = 0;
            for (AiGenMetric row : dayRows) {
                if (!AiGenMetric.OUTCOME_SUCCESS.equals(outcomeOf(row))) {
                    continue;
                }
                success++;
                int repairs = Math.max(0, row.getRepairRounds());
                if (row.getErrorCount() <= 0) {
                    errorFree++;
                }
                if (repairs == 0 && !row.isParseRepaired()) {
                    firstPass++;
                }
                totalWarnings += Math.max(0, row.getWarningCount());
                if (row.getWarningCount() > 0) {
                    samplesWithWarning++;
                }
                if (containsCode(row.getWarningCodes(), PROP_TYPE)
                        || containsCode(row.getErrorCodes(), PROP_TYPE)) {
                    propTypeHits++;
                }
            }
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", entry.getKey().toString());
            point.put("sampleCount", dayRows.size());
            point.put("successCount", success);
            point.put("successRate", ratio(success, dayRows.size()));
            // 成功样本为 0 时给 null 而不是 0：null 让折线断开，0 会画出一个"质量崩塌"的假点
            point.put("errorFreeRate", success == 0 ? null : ratio(errorFree, success));
            point.put("structureRate", success == 0 ? null : ratio(errorFree, success));
            point.put("firstPassRate", success == 0 ? null : ratio(firstPass, success));
            point.put("avgWarnings", success == 0 ? null : round((double) totalWarnings / success));
            // 警示率与 avgWarnings 回答两个问题：一个是"多少条带着警告"，一个是"平均几条"
            point.put("warningRate", success == 0 ? null : ratio(samplesWithWarning, success));
            point.put("propTypeRate", success == 0 ? null : ratio(propTypeHits, success));
            // 主指纹 + 当天是否混合：前端据此断线。
            // 早先是"取当天最后一条的指纹"，而一天里通常混着多个场景，
            // 于是每天指纹都不一样 → 每天切成一段 → 折线退化成一堆孤立的点。
            Condition condition = dominantCondition(dayRows);
            point.put("fingerprintHash", condition.fingerprint());
            point.put("mixedCondition", condition.mixed());
            points.add(point);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowDays", window);
        result.put("scene", scene == null || scene.isBlank() ? null : scene);
        result.put("includeEval", includeEval);
        result.put("sampleCount", rows.size());
        result.put("points", points);
        // 「跨天条件变过」按每天的**主指纹**比较：按行比几乎永远为 true
        result.put("fingerprintChanged", dominantTrail(rows).size() > 1);
        result.put("mixedCondition", mixedAnyDay(rows));
        return result;
    }

    /**
     * 拉取窗口内的样本，并排除两类**不该算进质量**的记录：
     * <ol>
     *   <li>每日自检 marker（按场景码，兼容老数据）；</li>
     *   <li>评测脚本产生的样本（{@code source=eval}）——除非调用方显式要包含。</li>
     * </ol>
     */
    private List<AiGenMetric> safeQuery(LocalDateTime since, String scene, boolean includeEval) {
        try {
            List<AiGenMetric> rows =
                    repository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(since);
            if (rows == null) {
                return List.of();
            }
            String sceneFilter = scene == null ? null : scene.trim();
            return rows.stream()
                    // 每日自检留下的 marker 不是「一次生成」，混进来会虚高零错率：
                    // marker 恒为 0 错误，连续开一个月，零错率会被抬高一截。
                    .filter(row -> !SELF_CHECK_SCENE.equals(row.getScene()))
                    // 评测流量默认排除：它走的是同一个接口，不排除就会把线上指标拉向评测环境水平
                    .filter(row -> includeEval || !AiGenMetric.SOURCE_EVAL.equals(row.getSource()))
                    .filter(row -> matchScene(row.getScene(), sceneFilter))
                    .toList();
        } catch (RuntimeException e) {
            log.warn("生成指标查询失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 场景匹配：支持前缀（{@code page_}）与精确值。
     * <p>
     * 前缀是主用法——页面场景有 {@code page_generate} / {@code page_modify} /
     * {@code page_generate_from_plan} 三个，逐个列举会在新增场景时静默漏掉。
     */
    private static boolean matchScene(String actual, String filter) {
        if (filter == null || filter.isBlank()) {
            return true;
        }
        if (actual == null) {
            return false;
        }
        if (filter.endsWith("*") || filter.endsWith("_")) {
            return actual.startsWith(filter.endsWith("*")
                    ? filter.substring(0, filter.length() - 1) : filter);
        }
        return actual.equals(filter);
    }

    /** 老数据没有 outcome 字段：按成功处理，否则历史样本会全部掉出统计 */
    private static String outcomeOf(AiGenMetric row) {
        String outcome = row.getOutcome();
        return outcome == null || outcome.isBlank() ? AiGenMetric.OUTCOME_SUCCESS : outcome;
    }

    /**
     * 采用率：唯一能回答「质量行不行」的信号。
     * <p>
     * <b>分母是「上报数」而不是「成功数」</b>（2026-11-27 修正）。
     * 原来用成功数，等于把两件事压进同一个比率：
     * <pre>
     *   上报覆盖率 = 有多少次生成带回了"用户用没用"的结论
     *   采用率     = 在上报了的那些里，用户实际用了多少
     * </pre>
     * 实测后果：接埋点前 {@code reported=6 / success=293}，页面显示「采用率 2.05%」，
     * 读起来像质量灾难，真实含义却只是「只有 2% 的生成带采用数据」。
     * 即使埋点接全，只要用户中途关页面不保存（拿不到结论），这个数仍会被拉低 ——
     * 于是它永远无法回答「质量好不好」，只会变成「上报接得全不全」。
     * <p>
     * 现在两者分开：{@code adoptedRate} 只在上报样本内计算，另给
     * {@code reportingCoverage} 表示数据完整度。**看采用率前先看覆盖率** ——
     * 覆盖率低时采用率不可信（样本可能有偏：愿意保存的人和直接关掉的人不一样）。
     * <p>
     * 拆成 asIs / edited 两个是为了指向不同改进：
     * <ul>
     *   <li>原样采用率低 → 质量本身不够好；</li>
     *   <li>改后采用率高但原样低 → 基本对，但有系统性偏差（值得挖具体模式）。</li>
     * </ul>
     *
     * @param rows    统计窗口内的指标行（已排除评测流量与自检标记）
     * @param success 其中的成功样本数，仅用于计算上报覆盖率
     */
    private static Map<String, Object> adoptionOf(List<AiGenMetric> rows, int success) {
        int asIs = 0;
        int edited = 0;
        int discarded = 0;
        int reported = 0;
        for (AiGenMetric row : rows) {
            String adoption = row.getAdoption();
            if (adoption == null || adoption.isBlank()) {
                continue;
            }
            reported++;
            if (AiGenMetric.ADOPTION_AS_IS.equals(adoption)) {
                asIs++;
            } else if (AiGenMetric.ADOPTION_EDITED.equals(adoption)) {
                edited++;
            } else if (AiGenMetric.ADOPTION_DISCARDED.equals(adoption)) {
                discarded++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        // 上报数单列：0 表示"还没接埋点"，不是"没人用"。
        // 不区分这两件事，会让页面在接入前一直显示 0% 采用率，看起来像质量灾难。
        result.put("reported", reported);
        result.put("asIsCount", asIs);
        result.put("editedCount", edited);
        result.put("discardedCount", discarded);

        if (reported == 0) {
            // 三个都 0 上报时一律给 null，不能给 0。
            // 理由与看板其它指标一致：0 会被趋势图当成"真实跌到 0"，
            // 而这里的真相是"这条管道还没跑"（实测 11-21/23/25 就是这种窗口）。
            // 覆盖率同样是 null：0/294 在算术上是 0，但它的语义是"没有判断过"，
            // 不是"判断过且全部没采用" —— 这两件事必须分开，否则接入埋点那天
            // 会凭空出现一次"覆盖率从 0 涨到 2.4%"的假改善。
            result.put("adoptedRate", null);
            result.put("asIsRate", null);
            result.put("reportingCoverage", null);
            return result;
        }
        result.put("adoptedRate", ratio(asIs + edited, reported));
        result.put("asIsRate", ratio(asIs, reported));
        // 覆盖率上限 1：失败样本也可能被"丢弃"上报（用户对超时结果点重来），
        // 那样 reported 会超过 success，不夹取会显示 >100%。
        result.put("reportingCoverage", success == 0 ? null : round(Math.min(1.0, (double) reported / success)));
        return result;
    }

    /**
     * 知识传导链：把「知识库变大了」和「质量变好了」接起来。
     * <p>
     * 做法是分组对比：有引用（{@code citationCount > 0}）的生成，零错率是否高于无引用的。
     * 差值为正说明知识在起作用；接近 0 说明知识没被用上、或者用上了但没关系。
     * <p>
     * ⚠️ 这是**相关性不是因果**：需求难易度会同时影响"有没有检索到"和"质量"。
     * 但它至少能把"知识库到底有没有被用"和"用了之后有没有差别"分开看，
     * 比完全没有度量强得多。看结论时配合 {@code retrievalCoverage} 一起读。
     */
    private static Map<String, Object> knowledgeUplift(List<AiGenMetric> rows) {
        int withCitation = 0;
        int withCitationClean = 0;
        int withoutCitation = 0;
        int withoutCitationClean = 0;
        int withExemplar = 0;
        int withExemplarClean = 0;
        int withoutExemplar = 0;
        int withoutExemplarClean = 0;
        int withReference = 0;
        int withReferenceClean = 0;
        int withoutReference = 0;
        int withoutReferenceClean = 0;
        for (AiGenMetric row : rows) {
            if (!AiGenMetric.OUTCOME_SUCCESS.equals(outcomeOf(row))) {
                continue;
            }
            boolean clean = row.getErrorCount() <= 0;
            if (row.getCitationCount() > 0) {
                withCitation++;
                if (clean) {
                    withCitationClean++;
                }
            } else {
                withoutCitation++;
                if (clean) {
                    withoutCitationClean++;
                }
            }
            if (row.getExemplarHitCount() > 0) {
                withExemplar++;
                if (clean) {
                    withExemplarClean++;
                }
            } else {
                withoutExemplar++;
                if (clean) {
                    withoutExemplarClean++;
                }
            }
            if (row.getReferencePageCount() > 0) {
                withReference++;
                if (clean) {
                    withReferenceClean++;
                }
            } else {
                withoutReference++;
                if (clean) {
                    withoutReferenceClean++;
                }
            }
        }
        int success = withCitation + withoutCitation;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("retrievalCoverage", success == 0 ? null : ratio(withCitation, success));
        result.put("citationGroupSize", withCitation);
        result.put("noCitationGroupSize", withoutCitation);
        result.put("citationUplift", uplift(withCitation, withCitationClean,
                withoutCitation, withoutCitationClean));
        result.put("exemplarHitRate", success == 0 ? null : ratio(withExemplar, success));
        result.put("exemplarGroupSize", withExemplar);
        result.put("noExemplarGroupSize", withoutExemplar);
        result.put("exemplarUplift", uplift(withExemplar, withExemplarClean,
                withoutExemplar, withoutExemplarClean));
        // 参考页（同模块已发布页面的骨架）单独一组。
        // 它和范例池是两条完全不同的通道：前者现在就有数据（虽然只有 1 个已发布页面），
        // 后者根本没有读取通道。混在一组里，会出现"范例池没接，uplift 却有值"这种自相矛盾。
        result.put("referencePageHitRate", success == 0 ? null : ratio(withReference, success));
        result.put("referencePageGroupSize", withReference);
        result.put("noReferencePageGroupSize", withoutReference);
        result.put("referencePageUplift", uplift(withReference, withReferenceClean,
                withoutReference, withoutReferenceClean));
        return result;
    }

    /** 两组零错率之差；任一组样本不足（<3）时给 null，避免两三条件冒出一个"提升 40pt" */
    private static Double uplift(int hitTotal, int hitClean, int missTotal, int missClean) {
        if (hitTotal < 3 || missTotal < 3) {
            return null;
        }
        return round((double) hitClean / hitTotal - (double) missClean / missTotal);
    }

    private static int distinctFingerprints(List<AiGenMetric> rows) {
        return (int) rows.stream()
                .map(AiGenMetric::getFingerprint)
                .filter(fp -> fp != null && !fp.isBlank())
                .distinct()
                .count();
    }

    /**
     * 一组样本的「主指纹」。
     *
     * @param fingerprint 出现次数最多的指纹；全为空时返回 {@code null}
     * @param mixed       这一组里出现了多于一个指纹
     */
    private record Condition(String fingerprint, boolean mixed) {
    }

    /**
     * 取主指纹（众数），平票时取字典序最小的。
     * <p>
     * <b>为什么需要它</b>：同一天通常混着多个场景（{@code page_generate} /
     * {@code page_modify} / {@code page_generate_from_plan}），而指纹里含场景。
     * 早先取"当天最后一条"，等于让"那天最后跑的是哪个场景"决定这天的指纹 ——
     * 实测 5 天窗口出现 5 个不同指纹，趋势图被迫每天切一段，
     * 折线退化成一堆孤立的点（屏幕上只有点、没有线）。
     * <p>
     * 平票取字典序最小是为了**结果可重复**：同样的数据每次算出来的分段必须一样，
     * 否则图表会在两次刷新之间莫名其妙地跳。
     */
    private static Condition dominantCondition(List<AiGenMetric> rows) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (AiGenMetric row : rows) {
            String fp = row.getFingerprint();
            if (fp == null || fp.isBlank()) {
                continue;
            }
            counts.merge(fp, 1, Integer::sum);
        }
        if (counts.isEmpty()) {
            return new Condition(null, false);
        }
        String best = null;
        int bestCount = -1;
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            int count = entry.getValue();
            boolean better = count > bestCount
                    || (count == bestCount && (best == null || entry.getKey().compareTo(best) < 0));
            if (better) {
                best = entry.getKey();
                bestCount = count;
            }
        }
        return new Condition(best, counts.size() > 1);
    }

    /** 按天取主指纹后的序列（正序、去重）：长度 >1 才说明「跨天条件变过」 */
    private static java.util.LinkedHashSet<String> dominantTrail(List<AiGenMetric> rows) {
        Map<LocalDate, List<AiGenMetric>> byDay = new TreeMap<>();
        for (AiGenMetric row : rows) {
            LocalDate day = row.getCreatedAt() == null
                    ? LocalDate.now() : row.getCreatedAt().toLocalDate();
            byDay.computeIfAbsent(day, key -> new ArrayList<>()).add(row);
        }
        java.util.LinkedHashSet<String> trail = new java.util.LinkedHashSet<>();
        for (List<AiGenMetric> dayRows : byDay.values()) {
            String fp = dominantCondition(dayRows).fingerprint();
            if (fp != null) {
                trail.add(fp);
            }
        }
        return trail;
    }

    /** 窗口内是否有任何一天混合了多个指纹 */
    private static boolean mixedAnyDay(List<AiGenMetric> rows) {
        Map<LocalDate, List<AiGenMetric>> byDay = new TreeMap<>();
        for (AiGenMetric row : rows) {
            LocalDate day = row.getCreatedAt() == null
                    ? LocalDate.now() : row.getCreatedAt().toLocalDate();
            byDay.computeIfAbsent(day, key -> new ArrayList<>()).add(row);
        }
        for (List<AiGenMetric> dayRows : byDay.values()) {
            if (dominantCondition(dayRows).mixed()) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsCode(List<String> codes, String target) {
        return codes != null && codes.contains(target);
    }

    /**
     * 聚合「码 + 属性路径」出现次数，返回出现最多的前 N 项。
     * <p>
     * 这是把观测接到改进上的关键一步：{@code propTypeRate} 只回答「有多少生成有类型问题」，
     * 而这个列表回答「该改哪几个属性 / 哪几条提示词规则」。
     *
     * @return {@code [{item, count}]}，item 形如 {@code "PROP_TYPE props.configField"}
     */
    /**
     * 高频问题 → 是否已经有规则项覆盖它。
     * <p>
     * <b>为什么必须带上「有没有覆盖」</b>：前端在每条问题旁边放了「汇入自成长」按钮，
     * 但那条问题可能**早就有规则项了**（挖掘器上一轮就挖过了）。
     * 此时点下去只会「归正」已有项（{@code refreshed++}），待处理不会多出一条 ——
     * 人看到的就是「点了汇入，自成长里没有增加」，以为功能坏了。
     * <p>
     * 实测就是这样：页面上的 {@code UNKNOWN_PROP ... legendPosition} 与自成长里
     * 「ChartPro 没有 legendPosition 这个属性」是同一条，已经 active 了。
     * <p>
     * 所以每个问题都带 {@code covered / itemStatus}，前端据此把按钮换成
     * 「已在自成长（生效中）」，而不是给一个点不出结果的按钮。
     */
    private List<Map<String, Object>> topIssueSignatures(List<AiGenMetric> rows, int limit) {
        Map<String, Integer> counter = new LinkedHashMap<>();
        for (AiGenMetric row : rows) {
            if (!AiGenMetric.OUTCOME_SUCCESS.equals(outcomeOf(row))
                    || row.getIssueSignatures() == null) {
                continue;
            }
            for (String signature : row.getIssueSignatures()) {
                if (signature == null || signature.isBlank()) {
                    continue;
                }
                counter.merge(signature, 1, Integer::sum);
            }
        }
        List<Map<String, Object>> result = new ArrayList<>();
        counter.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(limit)
                .forEach(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    // 用稳定签名（类型 + 属性路径）而不是带元素 id 的原始路径：
                    // id 每次生成都变，按它列出来的"高频"永远只有 1 次
                    item.put("item", entry.getKey());
                    item.put("count", entry.getValue());
                    item.put("dedupKey", "item:metric:" + entry.getKey());
                    String status = itemStatusOf("item:metric:" + entry.getKey());
                    item.put("covered", status != null);
                    item.put("itemStatus", status);
                    result.add(item);
                });
        return result;
    }

    /** 查这条签名对应的规则项状态；没有则 null */
    private String itemStatusOf(String dedupKey) {
        try {
            return itemRepository.findByDedupKey(dedupKey)
                    .map(com.free.ai.model.document.AiQualityItem::getStatus)
                    .orElse(null);
        } catch (RuntimeException e) {
            // 查不到不影响列表本身：只是按钮退化成"可汇入"
            return null;
        }
    }

    /**
     * 高频问题属性（按原始路径列，带「是否已有规则覆盖」）。
     * <p>
     * <b>为什么这里要判覆盖</b>：前端在每条问题旁放了「汇入自成长」按钮，
     * 但那条问题可能**早就有规则项了**。此时点下去只会归正已有项，
     * 待处理不会多一条 —— 人看到的就是「点了汇入，自成长里没有增加」，以为坏了。
     * 实测就是：页面上的 {@code UNKNOWN_PROP … legendPosition} 与自成长里
     * 「ChartPro 没有 legendPosition 这个属性」是同一条，且已 active。
     * <p>
     * <b>怎么在不查 schema 的情况下判断覆盖</b>：规则项的 dedupKey 形如
     * {@code item:metric:UNKNOWN_PROP|ChartPro|config.props.legendPosition}，
     * 而这里展示的路径形如 {@code UNKNOWN_PROP /elementsMap/el_x/config/props/legendPosition}。
     * 两者共享「错误码 + 属性路径」，只是中间的类型/元素 id 不同
     * （元素 id 每次生成都变，类型要查 schema 才知道）。所以按
     * {@code |code|propPath} 后缀匹配即可 —— 同一属性同一错误码，就是同一条规则。
     */
    private List<Map<String, Object>> topIssuePaths(List<AiGenMetric> rows, int limit) {
        Map<String, Integer> counter = new LinkedHashMap<>();
        for (AiGenMetric row : rows) {
            if (!AiGenMetric.OUTCOME_SUCCESS.equals(outcomeOf(row)) || row.getIssuePaths() == null) {
                continue;
            }
            for (String item : row.getIssuePaths()) {
                if (item == null || item.isBlank()) {
                    continue;
                }
                counter.merge(item, 1, Integer::sum);
            }
        }
        // 现有规则项的 dedupKey 后缀集合：一次取全（条数是个位数到几十）
        java.util.Set<String> coveredSuffixes = new java.util.HashSet<>();
        Map<String, String> statusBySuffix = new LinkedHashMap<>();
        try {
            for (com.free.ai.model.document.AiQualityItem item : itemRepository.findAll()) {
                String key = item.getDedupKey();
                if (key != null && key.startsWith("item:metric:")) {
                    String suffix = key.substring("item:metric:".length());
                    // suffix = CODE|Type|propPath → 取首段与末段拼成匹配键
                    String[] parts = suffix.split("\\|", 3);
                    if (parts.length == 3) {
                        String matchKey = parts[0] + "|" + parts[2];
                        coveredSuffixes.add(matchKey);
                        statusBySuffix.putIfAbsent(matchKey, item.getStatus());
                    }
                }
            }
        } catch (RuntimeException e) {
            // 取不到就当全部未覆盖：按钮退化成"可汇入"，不会误报"已覆盖"
        }
        List<Map<String, Object>> result = new ArrayList<>();
        counter.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(limit)
                .forEach(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("item", entry.getKey());
                    item.put("count", entry.getValue());
                    String matchKey = matchKeyOf(entry.getKey());
                    String status = matchKey == null ? null : statusBySuffix.get(matchKey);
                    item.put("covered", status != null);
                    item.put("itemStatus", status);
                    result.add(item);
                });
        return result;
    }

    /**
     * {@code "UNKNOWN_PROP /elementsMap/el_x/config/props/grids"}
     * → {@code "UNKNOWN_PROP|config.props.grids"}，与规则项后缀同构。
     * <p>
     * 路径归一化与 {@code IssueSignatures.normalizePath} 保持一致：
     * 去掉 {@code /elementsMap/<id>} 或 {@code /elements/<i>} 前缀，剩余部分用点连接。
     * 两处规则必须一致，否则「覆盖」永远判不出来。
     */
    public static String matchKeyOf(String issuePath) {
        if (issuePath == null) {
            return null;
        }
        int space = issuePath.indexOf(' ');
        if (space <= 0) {
            return null;
        }
        String code = issuePath.substring(0, space).trim();
        String path = issuePath.substring(space + 1).trim();
        String relative = path;
        if (relative.startsWith("/elementsMap/")) {
            int slash = relative.indexOf('/', "/elementsMap/".length());
            relative = slash < 0 ? "" : relative.substring(slash);
        } else if (relative.startsWith("/elements/")) {
            int slash = relative.indexOf('/', "/elements/".length());
            relative = slash < 0 ? "" : relative.substring(slash);
        }
        if (relative.startsWith("/")) {
            relative = relative.substring(1);
        }
        String propPath = relative.isBlank() ? "-" : relative.replace('/', '.');
        return code + "|" + propPath;
    }

    private static int clampDays(int days) {
        return Math.max(1, Math.min(days <= 0 ? 7 : days, MAX_WINDOW_DAYS));
    }

    private static double ratio(int part, int total) {
        return total <= 0 ? 0.0 : round((double) part / total);
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }
}

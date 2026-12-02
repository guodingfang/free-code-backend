package com.free.eval.support;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * {@code expect} 块的**合法键白名单**与效力分级。
 * <p>
 * 为什么需要这一层：{@code ExpectAssertions.translate} 只读它认识的那几个键，
 * 认不出的**静默忽略**。于是「AI 写题时把 requiredTypes 写成 requiredTpyes」
 * 不会报任何错 —— 那条断言永不生效，看板照样全绿。
 * 这是整个评测链路里最危险的一类失败：数据看起来完全正常。
 * <p>
 * 所以在校验侧（{@code upsertCase}）拒绝未知键，
 * 并给出拼写候选。**运行时不校验**：老数据、直接改库、内部工具仍要能跑；
 * 且运行期抛错会让整次评测失败，代价远大于收益。
 * <p>
 * 效力分级的意义：让写题的人知道哪些键**真的影响成败**。
 * 实测一条 run 的检查项分级显示，{@code expect} 里只有 {@code maxErrors}
 * 与 {@code forbidInventedApis} 能改变「页面是否可用」的结论，
 * 其余全是观察项（不影响可用率）。
 */
public final class ExpectKeys {

    /** 影响「页面可用」判定：进了 {@code ai_eval_policy.usableChecks} 或决定硬失败 */
    public static final String EFFECT_USABILITY = "usability";
    /** 仅记录为观察项：不达标只出现在 observations 里，不影响可用率 */
    public static final String EFFECT_OBSERVATION = "observation";

    /**
     * 键 → 效力。**这张表就是契约**，加键必须同时确认
     * {@code ExpectAssertions} / {@code EvalJudge} 真的消费它。
     */
    private static final Map<String, String> KEYS;

    static {
        Map<String, String> map = new LinkedHashMap<>();
        // ---- 结构 / 运行时：决定成败 ----
        map.put("maxErrors", EFFECT_USABILITY);
        // ---- 编造接口检测：进 usableChecks，硬失败 ----
        map.put("forbidInventedApis", EFFECT_USABILITY);
        // ---- 组件类型与结构关系 ----
        map.put("requiredTypes", EFFECT_OBSERVATION);
        map.put("requiredAnyTypes", EFFECT_OBSERVATION);
        map.put("forbiddenTypes", EFFECT_OBSERVATION);
        map.put("childRules", EFFECT_OBSERVATION);
        // ---- 数量与列数阈值 ----
        map.put("minDataCards", EFFECT_OBSERVATION);
        map.put("maxDataCards", EFFECT_OBSERVATION);
        map.put("minTableColumns", EFFECT_OBSERVATION);
        map.put("maxTableColumns", EFFECT_OBSERVATION);
        map.put("maxChartGrids", EFFECT_OBSERVATION);
        // ---- 等价组数量：配合 requiredAnyTypes 的「这一族里至少 N 个」----
        // 与 minDataCards 的区别：那个只认 DataCard 单类型，
        // 这个认整族（DataCard 或 MetricCard 都算）。
        map.put("minAnyTypeCount", EFFECT_OBSERVATION);
        map.put("maxAnyTypeCount", EFFECT_OBSERVATION);
        // ---- 资源引用 ----
        map.put("requiredApis", EFFECT_OBSERVATION);
        map.put("requiredDataSources", EFFECT_OBSERVATION);
        map.put("requiredDicts", EFFECT_OBSERVATION);
        map.put("requiredVariables", EFFECT_OBSERVATION);
        map.put("requiredFields", EFFECT_OBSERVATION);
        // ---- 图表系列 ----
        map.put("requiredSeriesTypes", EFFECT_OBSERVATION);
        map.put("forbiddenSeriesTypes", EFFECT_OBSERVATION);
        KEYS = Collections.unmodifiableMap(map);
    }

    /**
     * 已废弃的键：曾经存在、现在**没有任何代码消费**。
     * <p>
     * 保留这张表只为了给出准确的错误信息（"这个键已废弃，因为…"），
     * 而不是让它们继续躺在题库里假装在设防。
     */
    private static final Map<String, String> DEAD;

    static {
        Map<String, String> dead = new LinkedHashMap<>();
        dead.put("mustValidate",
                "语义已由 ai_eval_policy.usableChecks 的 validated 承担，本键从未被代码读取");
        dead.put("mustApply",
                "语义已由 ai_eval_policy.usableChecks 的 applySmoke 承担，本键从未被代码读取");
        dead.put("allowNoData",
                "语义已由 hasDataSource 内置规则承担（0 个数据组件即通过），本键从未被代码读取");
        dead.put("requiredMetrics",
                "无 backing 实现：需要数据源契约才能校验指标，当前做不到。已记入 knownGaps，不要假装支持");
        // ---- 2026-12-02 重构时退役的四个键 ----
        dead.put("capabilities",
                "2026-12-02 退役：被 ComponentGroups 等价组取代。"
                        + "要表达「要有图表」用 requiredAnyTypes:[ChartPro,LineChart,...]，不绑组件名");
        dead.put("minSelectOptions",
                "2026-12-02 退役：只认 Select 且不认静态 dataList，"
                        + "而一个有静态选项的下拉点开并不是空的。用它会让合法页面被判失败");
        dead.put("requiredStyleKeys",
                "2026-12-02 退役：样式不属于需求。它度量的是「写得像不像」，不是「做对没做对」");
        dead.put("maxWarnings",
                "2026-12-02 退役：warning 是契约问题（PROP_TYPE / UNKNOWN_PROP），"
                        + "该归质量口径（warningRate），不归评测。混进来会让需求类断言被契约噪声淹没");
        DEAD = Collections.unmodifiableMap(dead);
    }

    private ExpectKeys() {
    }

    public static Set<String> all() {
        return new LinkedHashSet<>(KEYS.keySet());
    }

    public static boolean isKnown(String key) {
        return key != null && KEYS.containsKey(key);
    }

    public static boolean isDead(String key) {
        return key != null && DEAD.containsKey(key);
    }

    public static String effectOf(String key) {
        return KEYS.get(key);
    }

    /**
     * 拼写候选：给"未知键"一个最接近的合法键，没有就返回 {@code null}。
     * <p>
     * 对外暴露是因为写题入口（{@code upsertCase}）需要它 —— 那里只记 warn 不抛错，
     * 但日志里给出候选能让人一次改对，而不是逐个试。
     */
    public static String suggest(String key) {
        return key == null || key.isBlank() ? null : closest(key);
    }

    /** 键 → 效力，供 {@code /cases/schema} 之类的接口暴露给前端/AI */
    public static Map<String, String> effects() {
        return KEYS;
    }

    /**
     * 校验一组键；有问题时抛出带**拼写候选**的异常。
     *
     * @param keys 用例 {@code expect} 里出现的全部键
     * @throws IllegalArgumentException 含未知键或已废弃键
     */
    public static void validate(Set<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        StringBuilder problems = new StringBuilder();
        for (String key : keys) {
            if (isKnown(key)) {
                continue;
            }
            if (problems.length() > 0) {
                problems.append("；");
            }
            if (isDead(key)) {
                problems.append("expect.").append(key).append(" 已废弃：").append(DEAD.get(key));
            } else {
                problems.append("expect.").append(key).append(" 不是合法键");
                String candidate = closest(key);
                if (candidate != null) {
                    problems.append("，是不是 ").append(candidate).append("？");
                }
            }
        }
        if (problems.length() > 0) {
            // 把合法键一并给出：让 AI/人一次改对，而不是逐个试错
            throw new IllegalArgumentException(problems + "。合法键：" + String.join(" / ", KEYS.keySet()));
        }
    }

    /**
     * 最接近的合法键（编辑距离 ≤ 2 或仅大小写差异）。
     * <p>
     * 为什么要给候选：AI 写题的典型错误是少一个字母或大小写错一位
     * （{@code requiredTpyes} / {@code RequiredTypes}），
     * 直接告诉它正确写法比让它自己猜快得多。
     */
    static String closest(String key) {
        String lower = key.toLowerCase();
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (String candidate : KEYS.keySet()) {
            if (candidate.equalsIgnoreCase(key)) {
                return candidate;
            }
            int distance = editDistance(lower, candidate.toLowerCase());
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        // 阈值 2：再远就不像拼写错误了，硬给候选反而误导
        return bestDistance <= 2 ? best : null;
    }

    private static int editDistance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] swap = prev;
            prev = cur;
            cur = swap;
        }
        return prev[b.length()];
    }
}

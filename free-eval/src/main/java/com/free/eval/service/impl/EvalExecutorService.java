package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.eval.model.document.AiEvalRun;
import com.free.eval.model.document.AiEvalRunTask;
import com.free.eval.repository.AiEvalRunRepository;
import com.free.eval.service.EvalAiClient;
import com.free.eval.service.EvalRenderService;
import com.free.eval.service.EvalVariantClient;
import com.free.eval.service.EvalCaseService;
import com.free.eval.service.EvalPolicyService;
import com.free.eval.service.EvalRunTaskService;
import com.free.eval.support.EvalStage;
import com.free.eval.support.PolicyChecks;
import com.free.eval.support.EvalJudge;
import com.free.eval.support.EvalJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 评测执行器：把「点一下按钮」变成「真的跑一遍并落库」。
 * <p>
 * 取代原来的外部 runner（PowerShell + Windows 计划任务 + Node 脚本）：
 * 那套东西的存在只是因为判定与执行写在 JS 里，所以需要一个能在装了 Node 的机器上
 * 定时拉任务的进程。判定搬进 Java 之后，执行器与 API 在同一个进程里就够了 ——
 * 少一个部署物、少一处 token 过期、少一套租约协调。
 * <p>
 * 仍然保留租约与拉模式：不是为了跨机器，而是为了**进程重启后不会重复跑**
 * （租约过期的 running 任务可被接管），以及"同一时刻只跑一个"这条成本约束。
 */
@Slf4j
@Service
public class EvalExecutorService {

    /** A/B 最少用例数：少于 5 条两臂差异是模型随机性，实测过 */
    private static final int MIN_AB_CASES = 5;

    private static final DateTimeFormatter RUN_ID_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss");

    private final EvalRunTaskService taskService;
    private final EvalCaseService caseService;
    private final EvalPolicyService policyService;
    private final EvalAiClient aiClient;
    private final EvalVariantClient variantClient;
    private final EvalRenderService renderService;
    private final boolean renderEnabled;
    private final AiEvalRunRepository runRepository;
    private final EvalJson evalJson;
    private final boolean enabled;
    private final String runnerId;

    /** 防止本实例上一轮还没跑完就又被调度进来（@Scheduled 默认单线程，这是双保险） */
    private final AtomicBoolean busy = new AtomicBoolean(false);

    public EvalExecutorService(
            EvalRunTaskService taskService,
            EvalCaseService caseService,
            EvalPolicyService policyService,
            EvalAiClient aiClient,
            EvalVariantClient variantClient,
            EvalRenderService renderService,
            @Value("${eval.render.enabled:false}") boolean renderEnabled,
            AiEvalRunRepository runRepository,
            EvalJson evalJson,
            @Value("${eval.runner.enabled:true}") boolean enabled) {
        this.taskService = taskService;
        this.caseService = caseService;
        this.policyService = policyService;
        this.aiClient = aiClient;
        this.variantClient = variantClient;
        this.renderService = renderService;
        this.renderEnabled = renderEnabled;
        this.runRepository = runRepository;
        this.evalJson = evalJson;
        this.enabled = enabled;
        this.runnerId = "free-eval@" + hostname() + "-" + UUID.randomUUID().toString().substring(0, 8);
        if (enabled && !renderEnabled) {
            // 说清楚这件事，否则用户点了 full 任务会看到"一直排队"，而 hint 会误导成"runner 没运行"
            log.warn("渲染烟测未启用（eval.render.enabled=false）："
                    + "mode=full 的任务不会被本实例领取，需要渲染请开启该开关并确保有 Chrome");
        }
    }

    /**
     * 每 20 秒看一次有没有待跑任务。
     * <p>
     * 比原来"每分钟一次"快，因为不再需要跨进程调度：任务是本进程自己排的，
     * 让用户等 1 分钟才开始跑没有道理。
     * 空闲时这次调用只是一次索引查询，成本可以忽略。
     */
    @Scheduled(fixedDelayString = "${eval.runner.poll-interval-ms:20000}",
            initialDelayString = "${eval.runner.initial-delay-ms:15000}")
    public void poll() {
        if (!enabled || !busy.compareAndSet(false, true)) {
            return;
        }
        try {
            // 两次领取，顺序有心机：
            //   ① 先领「不需要浏览器」的（struct / ab）—— 传 mode=null 表示不声明能力，
            //      后端据此只给非 full 任务，避免把跑不完的任务塞给没 Chrome 的实例；
            //   ② 没有别的任务时，若本实例启用了渲染，再领 full。
            // 只调一次 claim(…, "full") 是错的：那会只认 full，struct 任务反而永远领不到。
            Map<String, Object> claimed = taskService.claim(runnerId, null);
            if (!hasTask(claimed) && renderEnabled) {
                claimed = taskService.claim(runnerId, "full");
            }
            if (!hasTask(claimed)) {
                return;
            }
            // ⚠️ claim() 的返回是 {task: view(task)}，**不是**平铺的任务字段。
            // 早期这里直接取 claimed.get("taskId")，永远拿到 null：
            // 任务已被 claim 置成 running（stage=generate），执行器却以为"没领到"直接返回，
            // 表现就是「状态 running、进度永远 0、也没有任何异常日志」——
            // 这种"既没报错也没进展"的卡死最难查，所以这里显式解包并校验。
            Object taskNode = claimed.get("task");
            if (!(taskNode instanceof Map<?, ?> taskMap)) {
                return;
            }
            execute((Map<String, Object>) taskMap);        } catch (RuntimeException e) {
            log.warn("评测执行器本轮异常: {}", e.getMessage(), e);
        } finally {
            busy.set(false);
        }
    }

    /** claim() 的返回是 {task: {...}}；没领到是 {task: null} */
    private static boolean hasTask(Map<String, Object> claimed) {
        return claimed != null && claimed.get("task") instanceof Map<?, ?>;
    }

    /**
     * 本次任务跑的是哪一臂。
     * <p>
     * 默认 {@code auto} 而不是 {@code off}：漏传时按"照常注入"处理，
     * 与线上行为一致；如果默认成 off，一个漏传就会让所有人以为"规则没生效"。
     */
    private static String lessonModeOf(Map<String, Object> claimed) {
        Object raw = claimed == null ? null : claimed.get("lessonMode");
        String value = raw == null ? "" : String.valueOf(raw).trim().toLowerCase();
        return AiEvalRunTask.LESSON_OFF.equals(value)
                ? AiEvalRunTask.LESSON_OFF : AiEvalRunTask.LESSON_AUTO;
    }
    /** 跑完一个任务：逐条生成 → 判定 → 汇总 → 落库 → 报终态 */
    @SuppressWarnings("unchecked")
    private void execute(Map<String, Object> claimed) {
        String taskId = String.valueOf(claimed.get("taskId"));
        String mode = String.valueOf(claimed.getOrDefault("mode", AiEvalRunTask.MODE_STRUCT));
        // 规则注入模式跟着任务走：两臂对照的唯一差别就是这一个值
        String lessonMode = lessonModeOf(claimed);
        // A/B 是两臂对比，指标口径与单臂不同（累计 errors/warnings，不是"可用率"）
        if (AiEvalRunTask.MODE_AB.equals(mode)) {
            executeAb(taskId, claimed);
            return;
        }

        String runId = LocalDateTime.now().format(RUN_ID_FORMAT);
        List<Map<String, Object>> samples = resolveSamples(claimed);
        Map<String, Object> policy = policyService.activePolicy();
        JsonNode policyNode = evalJson.valueToTree(policy);
        List<String> urlPrefixes = urlPrefixes(policy);

        taskService.report(taskId, runnerId, Map.of("status", "running", "runId", runId,
                "total", samples.size(), "done", 0, "stage", EvalStage.GENERATE, "stageText", "开始"));

        List<Map<String, Object>> caseResults = new ArrayList<>();
        int done = 0;
        for (Map<String, Object> sample : samples) {
            String caseId = String.valueOf(sample.get("id"));
            // 逐条上报：11 条要跑十几分钟，只在轮末报进度等于"界面卡住不动"
            taskService.report(taskId, runnerId, Map.of("currentCase", caseId,
                    "done", done, "total", samples.size(), "stage", EvalStage.GENERATE, "stageText", "生成中"));

            Map<String, Object> runResult;
            try {
                runResult = aiClient.generate(buildRequest(sample), runId, lessonMode);
            } catch (RuntimeException e) {
                runResult = new LinkedHashMap<>();
                runResult.put("done", null);
                runResult.put("error", Map.of("code", -1, "message", String.valueOf(e.getMessage())));
                runResult.put("totalMs", 0);
            }
            @SuppressWarnings("unchecked")
            JsonNode expect = evalJson.valueToTree(sample.getOrDefault("expect", Map.of()));
            List<EvalJudge.Issue> issues = new ArrayList<>(EvalJudge.judge(
                    new EvalJudge.Input(runResult, expect, policyNode, urlPrefixes)));

            // full 模式：真渲染一遍，把结果并成 applySmoke 检查项。
            // 这是原来那个"假 full"补上的地方 —— 旧脚本收了 -Mode full 只是声明能力，
            // 从来没真的调过烟测，所以"能渲染"这条一直是人工两步跑出来的。
            if (renderEnabled) {
                // 显式报 render 阶段：渲染要等 9 秒 settle，期间如果不报，
                // 前端会一直显示「生成中」而进度条不动 —— 看起来像卡死。
                taskService.report(taskId, runnerId, Map.of("done", done, "total", samples.size(),
                        "stage", EvalStage.RENDER, "stageText", "渲染 " + caseId));
                issues.addAll(renderIssues(caseId, runResult, policyNode));
            }

            caseResults.add(toCaseResult(caseId, sample, runResult, issues, policyNode));
            done++;
            taskService.report(taskId, runnerId, Map.of("done", done, "total", samples.size(),
                    "stage", EvalStage.GENERATE, "stageText", "已完成 " + caseId));
        }

        ObjectNode payload = buildPayload(runId, caseResults, lessonMode, policyNode);
        persistRun(runId, payload);
        taskService.report(taskId, runnerId, Map.of("status", "succeeded", "runId", runId,
                "done", done, "total", samples.size(), "stage", EvalStage.DONE, "stageText", "完成"));
        log.info("评测完成 runId={} 用例 {} 条，结果已落库", runId, caseResults.size());
    }

    /**
     * A/B 双臂：同一批用例跑两遍，一遍不注入变体、一遍注入，然后按阈值自动裁决。
     * <p>
     * ⚠️ **恢复 testing 必须无条件执行**（finally）：{@code adopted} 会立即注入
     * 所有生产生成。一旦流程中断而变体停在 adopted，一条没验证过的要求会永久生效，
     * 而且没人知道它是怎么来的。这是原脚本里最重要的一条约束，迁移时不能丢。
     */
    @SuppressWarnings("unchecked")
    private void executeAb(String taskId, Map<String, Object> claimed) {
        Object variantIdRaw = claimed.get("variantId");
        String variantId = variantIdRaw == null ? null : String.valueOf(variantIdRaw);
        if (variantId == null || variantId.isBlank() || "null".equals(variantId)) {
            taskService.report(taskId, runnerId, Map.of("status", "failed",
                    "error", "A/B 模式必须指定 variantId"));
            return;
        }
        String runId = LocalDateTime.now().format(RUN_ID_FORMAT);
        List<Map<String, Object>> samples = resolveSamples(claimed);
        if (samples.size() < MIN_AB_CASES) {
            taskService.report(taskId, runnerId, Map.of("status", "failed",
                    "error", "用例数 " + samples.size() + " 少于 " + MIN_AB_CASES
                            + "：少数用例的差异是模型随机性，不能据此裁决变体"));
            return;
        }

        taskService.report(taskId, runnerId, Map.of("status", "running", "runId", runId,
                "total", samples.size() * 2, "done", 0, "stage", EvalStage.AB_BASELINE, "stageText", "A/B 开始"));
        Map<String, Object> baseline = null;
        Map<String, Object> candidate = null;
        try {
            taskService.report(taskId, runnerId, Map.of("stage", EvalStage.AB_BASELINE, "stageText", "臂A（基线，不注入）", "done", 0));
            variantClient.decide(variantId, "test", runId);
            baseline = runArm(samples, runId, lessonModeOf(claimed));

            taskService.report(taskId, runnerId, Map.of("stage", EvalStage.AB_CANDIDATE,
                    "stageText", "臂B（候选，注入）",
                    "done", samples.size()));
            variantClient.decide(variantId, "adopt", runId);
            candidate = runArm(samples, runId, lessonModeOf(claimed));
        } catch (RuntimeException e) {
            log.warn("A/B 执行中断 taskId={}: {}", taskId, e.getMessage());
            taskService.report(taskId, runnerId, Map.of("status", "failed",
                    "error", "A/B 执行中断：" + e.getMessage()));
            return;
        } finally {
            // 无条件回退：宁可让变体停在 testing，也不能让它停在 adopted
            try {
                variantClient.decide(variantId, "test", runId);
            } catch (RuntimeException e) {
                log.error("⚠️ 恢复变体 {} 为 testing 失败，请手工处理：{}", variantId, e.getMessage());
            }
        }

        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("id", variantId);
            body.put("baseline", baseline);
            body.put("candidate", candidate);
            body.put("autoDecide", true);
            Map<String, Object> decided = variantClient.abResult(body, runId);
            taskService.report(taskId, runnerId, Map.of("status", "succeeded", "runId", runId,
                    "done", samples.size() * 2, "total", samples.size() * 2,
                    "stage", EvalStage.AB_DECIDE, "stageText", "裁决：" + decided.getOrDefault("decision", "未知")));
        } catch (RuntimeException e) {
            taskService.report(taskId, runnerId, Map.of("status", "failed",
                    "error", "A/B 裁决失败：" + e.getMessage()));
        }
    }

    /** 跑一臂：逐条生成并累计 errors / warnings / 未通过校验数 / 生成失败数 */
    private Map<String, Object> runArm(List<Map<String, Object>> samples, String runId,
                                       String lessonMode) {
        int errors = 0;
        int warnings = 0;
        int invalid = 0;
        int failed = 0;
        for (Map<String, Object> sample : samples) {
            Map<String, Object> result;
            try {
                result = aiClient.generate(buildRequest(sample), runId, lessonMode);
            } catch (RuntimeException e) {
                failed++;
                continue;
            }
            JsonNode done = (JsonNode) result.get("done");
            if (done == null) {
                failed++;
                continue;
            }
            JsonNode validation = done.path("result").path("validation");
            errors += validation.path("errors").isArray() ? validation.path("errors").size() : 0;
            warnings += validation.path("warnings").isArray() ? validation.path("warnings").size() : 0;
            if (!done.path("result").path("validated").asBoolean(false)) {
                invalid++;
            }
        }
        Map<String, Object> arm = new LinkedHashMap<>();
        arm.put("errorCount", errors);
        arm.put("warningCount", warnings);
        arm.put("caseCount", samples.size());
        arm.put("invalid", invalid);
        arm.put("failed", failed);
        return arm;
    }

    /**
     * 渲染烟测的判定（三态，与历史口径一致）：
     * <ul>
     *   <li>渲染成功 → {@code applySmoke} 通过；</li>
     *   <li>未启用 / 拿不到结论 → {@code applySmoke:skipped}（观察项，不判负）；</li>
     *   <li>真有硬错误 → {@code applySmoke} 失败。</li>
     * </ul>
     * 为什么不把"渲染不了"一律判失败：评测环境里业务接口本来就取不到数据，
     * 图表不出 canvas 是环境限制而非生成质量。要区分的是"页面结构坏了"
     * 与"这个环境没有数据"——前者是缺陷，后者不是。
     */
    private List<EvalJudge.Issue> renderIssues(String caseId, Map<String, Object> runResult,
                                               JsonNode policy) {
        List<EvalJudge.Issue> issues = new ArrayList<>();
        JsonNode done = (JsonNode) runResult.get("done");
        JsonNode schema = done == null ? null : done.path("result").get("schema");
        if (schema == null || !schema.isObject()) {
            issues.add(new EvalJudge.Issue("applySmoke:skipped", false,
                    "没有可渲染的 schema", "soft"));
            return issues;
        }
        Map<String, Object> rendered;
        try {
            rendered = renderService.renderOnce(caseId, schema);
        } catch (RuntimeException e) {
            issues.add(new EvalJudge.Issue("applySmoke:skipped", false,
                    "渲染异常：" + e.getMessage(), "soft"));
            return issues;
        }
        Object error = rendered.get("error");
        if (error != null) {
            issues.add(new EvalJudge.Issue("applySmoke:skipped", false,
                    "无结论：" + error, "soft"));
            return issues;
        }
        if (Boolean.TRUE.equals(rendered.get("inconclusive"))) {
            issues.add(new EvalJudge.Issue("applySmoke:skipped", false,
                    "无结论：" + rendered.getOrDefault("reason", "编辑器自身异常"), "soft"));
            return issues;
        }
        boolean applicable = Boolean.TRUE.equals(rendered.get("applicable"));
        int canvas = rendered.get("canvasCount") instanceof Number n ? n.intValue() : 0;

        // 三态判定（与历史烟测口径一致）：
        //   ① 有图表但一条都没绑数据源 → 硬失败：这些图表永远不会渲染；
        //   ② 绑了数据源但 canvas=0   → 无结论：评测环境没有业务后端，接口取不到数据时图表本来就不出；
        //   ③ 其余 → 通过。
        // 不分这三态的话，任何"环境没数据"都会被记成"页面有缺陷"，
        // 红色一多就没人看了 —— 那比没有检查更糟。
        int charts = countCharts(schema);
        int boundCharts = countBoundCharts(schema);
        String chartNote = charts == 0 ? "无图表" : "图表 " + charts + " 个（绑数据源 " + boundCharts + " 个）";
        int exceptions = sizeOf(rendered.get("hardExceptions"));

        // 判定顺序有讲究：
        //   ① 真异常（Runtime.exceptionThrown）→ 页面确实崩了，判失败；
        //   ② 有图表却画不出来：没绑数据源是硬缺陷，绑了则是环境取不到数据 → 无结论；
        //   ③ 其余按硬错误判定。
        // 先看 ② 再看硬错误，是因为"canvas=0"往往伴随一堆资源报错，
        // 而那些报错正是"没有后端"的症状，不是页面本身的问题。
        if (exceptions > 0) {
            issues.add(new EvalJudge.Issue("applySmoke", false,
                    "页面抛出异常 " + exceptions + " 个" + firstError(rendered),
                    EvalJudge.severityOf("applySmoke", policy)));
            return issues;
        }
        if (charts > 0 && canvas == 0) {
            if (boundCharts == 0) {
                issues.add(new EvalJudge.Issue("applySmoke", false,
                        "图表未绑定数据源（" + charts + " 个图表，0 个绑了 apiId）",
                        EvalJudge.severityOf("applySmoke", policy)));
            } else {
                issues.add(new EvalJudge.Issue("applySmoke:skipped", false,
                        "无结论：图表已绑数据源但接口在评测环境不可达（canvas=0）", "soft"));
            }
            return issues;
        }

        String detail = "canvas=" + canvas + "，" + chartNote
                + "，硬错误=" + sizeOf(rendered.get("hardErrors"))
                + "，异常=0" + firstError(rendered);
        issues.add(new EvalJudge.Issue("applySmoke", applicable, detail,
                EvalJudge.severityOf("applySmoke", policy)));
        return issues;
    }

    /** 把第一条硬错误带进 detail：只报数量的话，事后完全看不出页面到底报了什么 */
    private static String firstError(Map<String, Object> rendered) {
        Object raw = rendered.get("hardErrors");
        if (raw instanceof List<?> list && !list.isEmpty()) {
            return "；首条：" + String.valueOf(list.get(0));
        }
        Object exceptions = rendered.get("hardExceptions");
        if (exceptions instanceof List<?> list && !list.isEmpty()) {
            return "；首条异常：" + String.valueOf(list.get(0));
        }
        return "";
    }

    /** 页面里的图表元素个数（canvas 期望值由它决定，不是"只要打开编辑器就该有 canvas"） */
    private static int countCharts(JsonNode schema) {
        return countElements(schema, Set.of("ChartPro", "BarChart", "ColumnChart", "LineChart", "PieChart"), null);
    }

    /** 其中真正绑了数据来源的个数 */
    private static int countBoundCharts(JsonNode schema) {
        return countElements(schema, Set.of("ChartPro", "BarChart", "ColumnChart", "LineChart", "PieChart"), true);
    }

    private static int countElements(JsonNode schema, Set<String> types, Boolean requireBound) {
        if (schema == null) {
            return 0;
        }
        JsonNode map = schema.path("elementsMap");
        if (!map.isObject()) {
            return 0;
        }
        int count = 0;
        for (JsonNode element : map) {
            if (!types.contains(element.path("type").asText(""))) {
                continue;
            }
            if (Boolean.TRUE.equals(requireBound)) {
                JsonNode api = element.path("config").path("api");
                boolean bound = !api.path("apiId").asText("").isBlank()
                        || !api.path("dictType").asText("").isBlank()
                        || !api.path("dataSourceCode").asText("").isBlank();
                if (!bound) {
                    continue;
                }
            }
            count++;
        }
        return count;
    }

    private static int sizeOf(Object value) {
        return value instanceof List<?> list ? list.size() : 0;
    }

    private List<Map<String, Object>> resolveSamples(Map<String, Object> claimed) {        Map<String, Object> active = caseService.activeSetView();
        Object raw = active == null ? null : active.get("samples");
        List<Map<String, Object>> all = new ArrayList<>();
        if (raw instanceof JsonNode node && node.isArray()) {
            for (JsonNode item : node) {
                all.add(evalJson.mapper().convertValue(item, Map.class));
            }
        }
        Object caseIds = claimed.get("caseIds");
        if (!(caseIds instanceof List<?> ids) || ids.isEmpty()) {
            return all;
        }
        List<Map<String, Object>> picked = new ArrayList<>();
        for (Object id : ids) {
            String target = String.valueOf(id);
            all.stream().filter(s -> target.equals(String.valueOf(s.get("id")))).findFirst()
                    .ifPresent(picked::add);
        }
        return picked.isEmpty() ? all : picked;
    }

    /** 按历史脚本的请求形状构造：scene + message + context{pageSchema, moduleId, locale} */
    private Map<String, Object> buildRequest(Map<String, Object> sample) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("pageSchema", emptyPageSchema());
        Object moduleId = sample.get("moduleId");
        if (moduleId != null) {
            context.put("moduleId", String.valueOf(moduleId));
        }
        context.put("locale", "zh-CN");

        Map<String, Object> body = new LinkedHashMap<>();
        Object scene = sample.get("scene");
        body.put("scene", scene == null ? "page_generate" : String.valueOf(scene));
        body.put("message", String.valueOf(sample.getOrDefault("prompt", "")));
        body.put("context", context);
        return body;
    }

    /**
     * 空页面骨架。
     * <p>
     * 必须给全字段：free-ai 的页面场景要求 {@code context.pageSchema} 存在，
     * 缺字段会在服务端就被判成参数错误（1001），而那种失败看起来像"生成质量差"。
     */
    private Map<String, Object> emptyPageSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("pageId", "");
        schema.put("pageName", "");
        schema.put("config", Map.of());
        schema.put("events", List.of());
        schema.put("apis", Map.of());
        schema.put("variables", List.of());
        schema.put("elements", List.of());
        schema.put("elementsMap", Map.of());
        schema.put("dicts", Map.of());
        schema.put("version", 1);
        return schema;
    }

    private Map<String, Object> toCaseResult(String caseId, Map<String, Object> sample,
                                             Map<String, Object> runResult,
                                             List<EvalJudge.Issue> issues, JsonNode policy) {
        List<String> failed = new ArrayList<>();
        List<String> failedHard = new ArrayList<>();
        List<String> observations = new ArrayList<>();
        for (EvalJudge.Issue issue : issues) {
            if (issue.ok()) {
                continue;
            }
            if ("soft".equals(issue.severity())) {
                observations.add(issue.name());
            } else {
                failedHard.add(issue.name());
            }
            failed.add(issue.name());
        }
        // 结构合法只看向运行时那几项；这一组从判据读（库里有就用库里的），
        // 过去代码里写死，导致改库里的 schemaChecks 完全没有效果。
        Set<String> schemaChecks = PolicyChecks.schemaChecks(policy);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", caseId);
        row.put("name", sample.get("name"));
        // 结构合法 = 只看向运行时那几项，与历史 schemaValid 的口径一致
        row.put("schemaValid", failedHard.stream().noneMatch(schemaChecks::contains));
        row.put("passed", failedHard.isEmpty());
        row.put("usable", failedHard.isEmpty());
        row.put("failed", failed);
        row.put("observations", observations);
        // 需求符合率：expect 派生断言里通过了几条。
        // 与 usable 是两个完全不同的问题 —— "能不能打开" vs "有没有按需求做"。
        Map<String, Object> requirement = new LinkedHashMap<>();
        int requirementTotal = 0;
        int requirementPassed = 0;
        for (EvalJudge.Issue issue : issues) {
            if (!EvalJudge.isRequirementCheck(issue.name())) {
                continue;
            }
            requirementTotal++;
            if (issue.ok()) {
                requirementPassed++;
            }
        }
        requirement.put("total", requirementTotal);
        requirement.put("passed", requirementPassed);
        row.put("requirementChecks", requirement);
        row.put("latencyMs", runResult.get("totalMs"));
        row.put("failedHardChecks", failedHard);
        // 渲染三态：前端靠它区分「没验证过」与「验证失败」。
        // 早期这里没写这个字段，接口恒返回 null，前端只好一律显示"未知" ——
        // 那会让「这次没开渲染」看起来像「渲染失败了」。
        row.put("renderStatus", renderStatusOf(issues));
        row.put("checks", issues.stream().map(i -> {
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("name", i.name());
            check.put("ok", i.ok());
            check.put("detail", i.detail());
            check.put("severity", i.severity());
            return check;
        }).toList());
        @SuppressWarnings("unchecked")
        JsonNode done = (JsonNode) runResult.get("done");
        if (done != null) {
            row.put("validation", evalJson.mapper().convertValue(
                    done.path("result").path("validation"), Map.class));
        }
        return row;
    }

    /**
     * 渲染三态，供前端区分「没验证过」与「验证失败」：
     * <ul>
     *   <li>{@code not_run}：本次没开渲染（struct 模式），这一条**没被验证过**；</li>
     *   <li>{@code passed}：真渲染过且通过；</li>
     *   <li>{@code inconclusive}：渲染了但得不出结论（编辑器自身异常 / 环境取不到数据）；</li>
     *   <li>{@code failed}：真渲染失败。</li>
     * </ul>
     * 不区分这四种的话，界面只能显示「未知」，而「没验证」和「验证失败」
     * 会被画成同一个样子 —— 前者是没测，后者是坏了，处理方式完全不同。
     */
    private static String renderStatusOf(List<EvalJudge.Issue> issues) {
        for (EvalJudge.Issue issue : issues) {
            if ("applySmoke".equals(issue.name())) {
                return issue.ok() ? "passed" : "failed";
            }
            if ("applySmoke:skipped".equals(issue.name())) {
                return "inconclusive";
            }
        }
        return "not_run";
    }

    /**
     * 汇总成与历史 publish 同构的 payload，看板与回归都按这个结构读。
     * <p>
     * 包级可见是为了单测能直接验证聚合口径（需求符合率的分母是"断言条数"而不是"用例数"）。
     */
    ObjectNode buildPayload(String runId, List<Map<String, Object>> caseResults,
                            String lessonMode, JsonNode policy) {
        int total = caseResults.size();
        int passed = (int) caseResults.stream().filter(c -> Boolean.TRUE.equals(c.get("schemaValid"))).count();
        int observationGaps = caseResults.stream()
                .mapToInt(c -> ((List<?>) c.getOrDefault("observations", List.of())).size()).sum();

        // 已知问题豁免：这些用例**从可用率分母里剔除**，而不是判成可用。
        // 两者差别很大：剔除是"这次不算数"，判成可用是"假装它好了" ——
        // 后者会让趋势永久性地好看，而且以后修好了也看不出来。
        Set<String> exempt = PolicyChecks.allowedUnusableCases(policy);
        int counted = 0;
        int usable = 0;
        int exempted = 0;
        for (Map<String, Object> item : caseResults) {
            String id = String.valueOf(item.get("id"));
            if (exempt.contains(id)) {
                exempted++;
                continue;
            }
            counted++;
            if (Boolean.TRUE.equals(item.get("usable"))) {
                usable++;
            }
        }

        // 渲染三态的真实计数。过去这个字段恒为 0（执行器从不写），
        // 前端据此无法区分"没开渲染"与"渲染有结论" —— 那就等于没有这个字段。
        int renderInconclusive = (int) caseResults.stream()
                .filter(c -> "inconclusive".equals(c.get("renderStatus")))
                .count();
        int renderPassed = (int) caseResults.stream()
                .filter(c -> "passed".equals(c.get("renderStatus")))
                .count();
        int renderFailed = (int) caseResults.stream()
                .filter(c -> "failed".equals(c.get("renderStatus")))
                .count();

        // 需求符合率：分母是 expect 派生断言的总条数（跨用例累加），不是在"用例数"里算。
        // 用条数而不是用例数，是因为有的题 15 条断言、有的题 1 条：
        // 按用例平均会让只有 1 条断言的简单题和 15 条的复杂题同权，读起来偏乐观。
        int[] requirement = requirementTotals(caseResults);
        int requirementTotal = requirement[0];
        int requirementPassed = requirement[1];

        ObjectNode root = JsonNodeFactory.instance.objectNode();
        root.put("runId", runId);
        ObjectNode schema = root.putObject("schema");
        schema.put("total", total);
        schema.put("passed", passed);
        schema.put("failed", total - passed);
        schema.put("usable", usable);
        schema.put("usableRate", counted == 0 ? 0d : Math.round(usable * 1000d / counted) / 1000d);
        // 分母与豁免都显式给出：只给一个比率，没人知道它是 8/11 还是 8/9
        schema.put("usableBase", counted);
        schema.put("exemptedCases", exempted);
        schema.put("metricVersion", 4);
        // 这次跑的是哪一臂。没有它，两次任务的结果混在一起就看不出差别来自哪里。
        schema.put("lessonMode", lessonMode == null ? AiEvalRunTask.LESSON_AUTO : lessonMode);
        schema.put("observationGaps", observationGaps);
        schema.put("renderInconclusive", renderInconclusive);
        schema.put("renderPassed", renderPassed);
        schema.put("renderFailed", renderFailed);
        // 需求符合率：null 表示"这次没有任何需求类断言"（例如只跑了纯结构断言的历史用例集），
        // 不能写成 0 —— 0 会被读成"需求全没满足"，而真相是"没测"。
        if (requirementTotal == 0) {
            schema.putNull("requirementRate");
        } else {
            schema.put("requirementRate",
                    Math.round(requirementPassed * 1000d / requirementTotal) / 1000d);
        }
        schema.put("requirementTotal", requirementTotal);
        schema.put("requirementPassed", requirementPassed);
        schema.put("generatedAt", LocalDateTime.now().toString());
        ArrayNode cases = schema.putArray("cases");
        for (Map<String, Object> item : caseResults) {
            cases.add(evalJson.valueToTree(item));
        }
        return root;
    }

    /**
     * 汇总需求类断言：返回 {@code [total, passed]}。
     * <p>
     * 抽出来是为了能被单测直接验证「分母到底是什么」：
     * 分母是断言条数，不是用例数 —— 11 条题里有的题 15 条断言、有的题 1 条，
     * 按用例平均会让简单题和复杂题同权，读起来系统性偏乐观。
     */
    static int[] requirementTotals(List<Map<String, Object>> caseResults) {
        int total = 0;
        int passed = 0;
        if (caseResults == null) {
            return new int[]{0, 0};
        }
        for (Map<String, Object> item : caseResults) {
            if (item == null) {
                continue;
            }
            if (item.get("requirementChecks") instanceof Map<?, ?> map) {
                total += map.get("total") instanceof Number n ? n.intValue() : 0;
                passed += map.get("passed") instanceof Number n ? n.intValue() : 0;
            }
        }
        return new int[]{total, passed};
    }

    private void persistRun(String runId, ObjectNode payload) {
        AiEvalRun run = runRepository.findByRunId(runId).orElseGet(AiEvalRun::new);
        run.setRunId(runId);
        run.setGeneratedAt(LocalDateTime.now());
        run.setPublishedBy("free-eval-executor");
        run.setPublishedAt(LocalDateTime.now());
        run.setPayloadJson(payload.toString());
        runRepository.save(run);
    }

    private List<String> urlPrefixes(Map<String, Object> policy) {
        Object raw = policy == null ? null : policy.get("apiUrlPrefixes");
        List<String> result = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    result.add(String.valueOf(item));
                }
            }
        }
        return result;
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }
}

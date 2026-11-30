package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.eval.model.document.AiEvalRunTask;
import com.free.eval.repository.AiEvalRunTaskRepository;
import com.free.eval.service.EvalCaseService;
import com.free.eval.service.EvalRunTaskService;
import com.free.eval.support.EvalStage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 评测运行任务实现。
 * <p>
 * 设计上刻意把「发起」与「执行」尽量做薄：
 * <ul>
 *   <li>发起只写一条 queued 任务，不碰生成；</li>
 *   <li>执行由 runner 拉取，服务端只维护状态与租约；</li>
 *   <li>进度靠 runner 上报，服务端不猜。</li>
 * </ul>
 * 这样即使 runner 挂了，页面也只是看到"任务卡住"，而不是整个服务不可用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalRunTaskServiceImpl implements EvalRunTaskService {

    private static final String STATUS_QUEUED = "queued";
    private static final String STATUS_RUNNING = "running";
    private static final String STATUS_SUCCEEDED = "succeeded";
    private static final String STATUS_FAILED = "failed";
    private static final String STATUS_CANCELLED = "cancelled";

    private static final List<String> ACTIVE_STATUSES = List.of(STATUS_QUEUED, STATUS_RUNNING);

    /** 幂等窗口：10 分钟内同参数重复提交视为同一次操作（用户手抖点两下不该烧两遍钱） */
    private static final int IDEMPOTENT_MINUTES = 10;

    /**
     * 租约时长。
     * <p>
     * runner 在**每条用例开始前和结束后**各上报一次，顺带续约。所以这个值必须
     * **大于单条用例的最长耗时**，否则长用例跑到一半租约就过期，下一个 runner 会接管 →
     * 同一条用例被两个进程各跑一遍，白烧 token。
     * <p>
     * 实测：{@code P2-G11}（page_modify）单条约 182 秒；生成超时上限 {@code --timeout} 默认 300 秒。
     * 取 8 分钟 = 5 分钟超时 + 3 分钟余量。
     * <p>
     * 早期是 2 分钟（按"每 30s 心跳"设想），但上报只在用例边界发生，不是真心跳 ——
     * 2 分钟对 3 分钟的 G11 必然不够。
     */
    private static final int LEASE_MINUTES = 8;

    /**
     * A/B 最少用例数。
     * <p>
     * 为什么是 5 而不是 2：实测 2 条用例时两臂各有输赢、完全对称 ——
     * 那是模型随机性，不是变体效果。门槛在服务端拦，任何调用方都绕不过去。
     */
    private static final int AB_MIN_CASES = 5;

    /**
     * 单条用例的耗时估算（分钟）。
     * <p>
     * 实测 11 条约 6–15 分钟，取 1 分钟/条偏保守：宁可预告久一点，
     * 也不要让人点了之后发现"比说的慢一倍"。
     */
    private static final double MINUTES_PER_CASE = 1.0;

    /** 单条用例的生成次数：11 条全量约 20 万 tokens 的实测换算基准 */
    private static final int TOKENS_PER_CASE = 18_000;

    private final AiEvalRunTaskRepository repository;
    private final EvalCaseService evalCaseService;
    private final ObjectMapper objectMapper;

    @Override
    public Map<String, Object> start(Map<String, Object> body, String username) {
        String mode = normalizeMode(body == null ? null : text(body.get("mode")));
        List<String> caseIds = caseIdsOf(body);
        int repeat = repeatOf(body);
        String variantId = body == null ? null : text(body.get("variantId"));
        // A/B 必须指定变体：没有变体就没有"基线 vs 候选"这一对比对对象
        if (AiEvalRunTask.MODE_AB.equals(mode) && !StringUtils.hasText(variantId)) {
            throw new IllegalArgumentException(
                    "mode=ab 必须提供 variantId（要验证哪条变体）");
        }
        if (AiEvalRunTask.MODE_AB.equals(mode)) {
            // 门槛来自实测：2 条用例时两臂各有输赢、完全对称，那是模型随机性而不是变体效果。
            // 放在服务端拦，任何调用方（页面 / curl / 脚本）都绕不过去。
            int effective = caseIds.isEmpty() ? activeCaseCount() : caseIds.size();
            if (effective < AB_MIN_CASES) {
                throw new IllegalArgumentException("A/B 至少要 " + AB_MIN_CASES
                        + " 条用例（当前 " + effective + " 条）。少于它两臂差异是模型随机性，"
                        + "不能据此采纳变体；请去掉 caseIds 跑全量或显式指定更多");
            }
        }
        int total = totalOf(caseIds, repeat, mode);

        Map<String, Object> estimate = estimateMap(total, mode);

        // 互斥：一次全量烧 20 万 token，允许并发点两次等于允许烧两次钱
        AiEvalRunTask running = firstActive();
        if (running != null) {
            // 幂等优先于拒绝：同参数 10 分钟内重复提交，返回已有任务而不是报错
            if (sameRequest(running, mode, caseIds, repeat, variantId)
                    && running.getCreatedAt() != null
                    && running.getCreatedAt().isAfter(
                    LocalDateTime.now().minusMinutes(IDEMPOTENT_MINUTES))) {
                Map<String, Object> result = view(running);
                result.put("reused", true);
                result.put("estimate", estimate);
                return result;
            }
            throw new IllegalStateException(
                    "已有运行中的评测任务 " + running.getTaskId() + "（" + running.getStatus()
                            + "），请等它结束或先取消。并发跑两次会双倍消耗 token");
        }

        LocalDateTime now = LocalDateTime.now();
        AiEvalRunTask task = new AiEvalRunTask();
        task.setTaskId(new ObjectId().toHexString());
        task.setStatus(STATUS_QUEUED);
        task.setMode(mode);
        task.setVariantId(variantId);
        task.setCaseIdsJson(writeIds(caseIds));
        task.setRepeat(repeat);
        task.setLessonMode(lessonModeOf(body));
        task.setTotal(total);
        task.setDone(0);
        task.setStage(EvalStage.QUEUED);
        task.setCreatedBy(username);
        task.setCreatedAt(now);
        repository.save(task);
        log.info("评测任务已创建 taskId={} mode={} cases={} repeat={} variantId={} by={}",
                task.getTaskId(), mode, caseIds.isEmpty() ? "全集" : caseIds.size(), repeat,
                variantId, username);

        Map<String, Object> result = view(task);
        result.put("reused", false);
        result.put("estimate", estimate);
        return result;
    }

    @Override
    public Map<String, Object> status(String taskId) {
        AiEvalRunTask task = require(taskId);
        return view(task);
    }

    @Override
    public List<Map<String, Object>> recent(int limit) {
        int size = Math.max(1, Math.min(limit, 20));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AiEvalRunTask task : repository.findTop20ByOrderByCreatedAtDesc()) {
            if (rows.size() >= size) {
                break;
            }
            rows.add(view(task));
        }
        return rows;
    }

    @Override
    public Map<String, Object> cancel(String taskId, String username) {
        AiEvalRunTask task = require(taskId);
        if (!ACTIVE_STATUSES.contains(task.getStatus())) {
            // 终态不可再变：已跑完的任务"取消"没有意义，报错比静默成功更诚实
            throw new IllegalStateException("任务已结束（" + task.getStatus() + "），无法取消");
        }
        task.setStatus(STATUS_CANCELLED);
        task.setStage(EvalStage.CANCELLED);
        // 取消也要给展示文案：否则前端显示「阶段：已取消」却没有一句人话，
        // 而其它终态都有（"完成"）。同一个字段不能只在一半路径上填。
        task.setStageText("已取消");
        task.setFinishedAt(LocalDateTime.now());
        task.setLeaseOwner(null);
        task.setLeaseUntil(null);
        repository.save(task);
        log.info("评测任务已取消 taskId={} by={}（runner 下次心跳时会放弃）", taskId, username);
        return view(task);
    }

    @Override
    public Map<String, Object> estimate(List<String> caseIds, int repeat, String mode) {
        // 按传入的 mode 算：ab 两臂各跑一遍，生成数翻倍，estimateMap 会给 arms=2。
        // 之前这里写死 struct，使 estimateMap 里的 ab 分支不可达 —— 前端只能自己 ×2，
        // 而"成本预告"存在的意义就是让用户在点确认前看到真实花费。
        String normalized = StringUtils.hasText(mode)
                ? normalizeMode(mode) : AiEvalRunTask.MODE_STRUCT;
        int total = totalOf(caseIds, repeat, normalized);
        return estimateMap(total, normalized);
    }

    @Override
    public Map<String, Object> claim(String runnerId, String mode) {
        if (!StringUtils.hasText(runnerId)) {
            throw new IllegalArgumentException("runnerId 不能为空：租约要靠它识别归属");
        }
        String normalizedMode = StringUtils.hasText(mode)
                ? normalizeMode(mode) : null;
        LocalDateTime now = LocalDateTime.now();
        // 先看排队中的（先进先出），再看租约过期的 running（runner 崩了要能被人接手）
        for (AiEvalRunTask task : repository.findByStatusOrderByCreatedAtAsc(STATUS_QUEUED)) {
            if (!modeMatches(task.getMode(), normalizedMode)) {
                continue;
            }
            return lease(task, runnerId, now);
        }
        for (AiEvalRunTask task : repository.findByStatusIn(List.of(STATUS_RUNNING))) {
            if (!modeMatches(task.getMode(), normalizedMode)) {
                continue;
            }
            if (task.getLeaseUntil() != null && task.getLeaseUntil().isAfter(now)) {
                continue;
            }
            log.warn("接管租约过期的评测任务 taskId={}（原持有者 {}）",
                    task.getTaskId(), task.getLeaseOwner());
            return lease(task, runnerId, now);
        }
        // 没任务不是错误：runner 会继续轮询
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("task", null);
        return empty;
    }

    @Override
    public Map<String, Object> report(String taskId, String runnerId, Map<String, Object> body) {
        AiEvalRunTask task = require(taskId);
        if (body == null) {
            throw new IllegalArgumentException("body 不能为空");
        }
        // 只有持有租约的 runner 能改状态：否则被抢占的旧 runner 会把新任务覆盖掉
        if (StringUtils.hasText(task.getLeaseOwner()) && StringUtils.hasText(runnerId)
                && !task.getLeaseOwner().equals(runnerId)) {
            throw new IllegalStateException("任务已被 " + task.getLeaseOwner() + " 接管，无法上报");
        }
        String stage = text(body.get("stage"));
        if (StringUtils.hasText(stage)) {
            // 上报方现在应给**枚举码**（见 EvalStage）。旧 runner 给的是英文 code，兼容。
            // 认不出来的值不吞掉：留着并在日志里点名，否则又是一个"写错了却静默生效"。
            if (!EvalStage.isKnown(stage)) {
                log.warn("任务 {} 上报了未知 stage={}，已按原值保存；"
                        + "合法值见 EvalStage（若这是中文文案，应改放到 stageText 字段）",
                        taskId, stage);
            }
            task.setStage(stage);
        }
        // 展示文案单独一列：中文可以带动态内容（"已完成 P2-G09"），不参与任何逻辑判断
        if (body.containsKey("stageText")) {
            task.setStageText(text(body.get("stageText")));
        }
        // 当前跑到哪条用例：页面上"正在生成 P2-G11"比一个不动的百分比有用得多
        if (body.containsKey("currentCase")) {
            task.setCurrentCase(text(body.get("currentCase")));
        }
        Integer done = intOrNull(body.get("done"));
        if (done != null) {
            task.setDone(Math.max(0, done));
        }
        Integer total = intOrNull(body.get("total"));
        if (total != null && total > 0) {
            task.setTotal(total);
        }
        String runId = text(body.get("runId"));
        if (StringUtils.hasText(runId)) {
            task.setRunId(runId);
        }
        String status = text(body.get("status"));
        if (StringUtils.hasText(status)) {
            applyStatus(task, status, text(body.get("error")));
        } else {
            // 只报进度不报状态：续一次租约，避免长任务中途被抢
            task.setLeaseUntil(LocalDateTime.now().plusMinutes(LEASE_MINUTES));
        }
        task.setHeartbeatAt(LocalDateTime.now());
        repository.save(task);
        return view(task);
    }

    // ------------------------------------------------------------------ 内部

    private void applyStatus(AiEvalRunTask task, String status, String error) {
        switch (status) {
            case STATUS_RUNNING -> {
                task.setStatus(STATUS_RUNNING);
                if (task.getStartedAt() == null) {
                    task.setStartedAt(LocalDateTime.now());
                }
                task.setLeaseUntil(LocalDateTime.now().plusMinutes(LEASE_MINUTES));
            }
            case STATUS_SUCCEEDED -> {
                task.setStatus(STATUS_SUCCEEDED);
                task.setFinishedAt(LocalDateTime.now());
                task.setDone(task.getTotal());
                task.setLeaseOwner(null);
                task.setLeaseUntil(null);
            }
            case STATUS_FAILED -> {
                task.setStatus(STATUS_FAILED);
                task.setFinishedAt(LocalDateTime.now());
                task.setError(error);
                task.setLeaseOwner(null);
                task.setLeaseUntil(null);
            }
            case STATUS_CANCELLED -> {
                task.setStatus(STATUS_CANCELLED);
                task.setFinishedAt(LocalDateTime.now());
                task.setLeaseOwner(null);
                task.setLeaseUntil(null);
            }
            case STATUS_QUEUED -> task.setStatus(STATUS_QUEUED);
            default -> throw new IllegalArgumentException("未知状态: " + status);
        }
        // 终态补 stage 兜底：上报方可能只给 status 不给 stage，
        // 否则一个已失败的任务会一直显示「生成中」——那比不显示更误导。
        if (STATUS_SUCCEEDED.equals(status) || STATUS_FAILED.equals(status)) {
            task.setStage(EvalStage.DONE);
            if (!StringUtils.hasText(task.getStageText())) {
                task.setStageText(STATUS_FAILED.equals(status) ? "失败" : "完成");
            }
        } else if (STATUS_CANCELLED.equals(status)) {
            task.setStage(EvalStage.CANCELLED);
            if (!StringUtils.hasText(task.getStageText())) {
                task.setStageText("已取消");
            }
        }
    }

    private Map<String, Object> lease(AiEvalRunTask task, String runnerId, LocalDateTime now) {
        task.setStatus(STATUS_RUNNING);
        task.setLeaseOwner(runnerId);
        task.setLeaseUntil(now.plusMinutes(LEASE_MINUTES));
        task.setHeartbeatAt(now);
        if (task.getStartedAt() == null) {
            task.setStartedAt(now);
        }
        if (!StringUtils.hasText(task.getStage()) || STATUS_QUEUED.equals(task.getStage())) {
            task.setStage(EvalStage.GENERATE);
        }
        repository.save(task);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("task", view(task));
        return result;
    }

    private AiEvalRunTask require(String taskId) {
        if (!StringUtils.hasText(taskId)) {
            throw new IllegalArgumentException("taskId 不能为空");
        }
        return repository.findByTaskId(taskId)
                .orElseThrow(() -> new IllegalArgumentException("任务不存在: " + taskId));
    }

    private AiEvalRunTask firstActive() {
        List<AiEvalRunTask> active = repository.findByStatusIn(ACTIVE_STATUSES);
        return active == null || active.isEmpty() ? null : active.get(0);
    }

    private boolean sameRequest(AiEvalRunTask task, String mode, List<String> caseIds,
                                int repeat, String variantId) {
        return mode.equals(task.getMode())
                && repeat == task.getRepeat()
                && caseIds.equals(readIds(task.getCaseIdsJson()))
                && java.util.Objects.equals(variantId, task.getVariantId());
    }

    /**
     * 总生成次数。
     * <p>
     * A/B 是**两臂**（基线 + 候选），所以乘 2 —— 否则页面的进度条永远只走到一半。
     */
    private int totalOf(List<String> caseIds, int repeat, String mode) {
        int count = caseIds.size();
        if (count == 0) {
            count = activeCaseCount();
        }
        int perArm = Math.max(1, count) * repeat;
        return AiEvalRunTask.MODE_AB.equals(mode) ? perArm * 2 : perArm;
    }

    private Map<String, Object> estimateMap(int total, String mode) {
        Map<String, Object> estimate = new LinkedHashMap<>();
        estimate.put("generations", total);
        // ⚠️ 必须是 int 而不是 long：free-common 的 JacksonConfig 把 Long 全局序列化成字符串
        // （防 JS 大整数精度丢失），于是 Math.round(long) 会让本字段变成 "22"，
        // 与同响应里的 generations(22) 类型不一致 —— 前端做 minutes > 30 这类比较会得到
        // 字符串比较的结果。这三个字段语义上是同类数值，必须同类型。
        estimate.put("minutes", (int) Math.round(total * MINUTES_PER_CASE));
        estimate.put("tokens", total * TOKENS_PER_CASE);
        estimate.put("mode", mode);
        // full 模式多一阶段浏览器渲染；ab 模式不改渲染，只是同题跑两臂
        estimate.put("needsBrowser", AiEvalRunTask.MODE_FULL.equals(mode));
        if (AiEvalRunTask.MODE_AB.equals(mode)) {
            // 说清"为什么这次生成数是普通评测的两倍"：两臂各跑一遍
            estimate.put("arms", 2);
            estimate.put("note", "A/B 两臂：基线（变体不注入）+ 候选（变体注入），跑完自动裁决");
        }
        return estimate;
    }

    private Map<String, Object> view(AiEvalRunTask task) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("taskId", task.getTaskId());
        result.put("status", task.getStatus());
        result.put("mode", task.getMode());
        result.put("variantId", task.getVariantId());
        result.put("caseIds", readIds(task.getCaseIdsJson()));
        result.put("repeat", task.getRepeat());
        // 规则注入模式：两臂对照靠它区分"哪一次是开着的"。
        // 老任务没有这一列 → 返回 null 而不是兜底成 auto：
        // 那些 run 当时根本没有规则可注入，标成 auto 会让人以为对照组跑过了。
        result.put("lessonMode", task.getLessonMode());
        result.put("total", task.getTotal());
        result.put("done", task.getDone());
        // stage 归一化后再返回：老数据里可能有漂移时代的死值（drift/apply/publish），
        // 前端不该为它们写映射。归一化只在**读出时**做，库里原值不动物（保留可追溯性）。
        String rawStage = task.getStage();
        String stage = EvalStage.normalize(rawStage);
        result.put("stage", stage == null ? rawStage : stage);
        // 展示文案：有就用库里的，没有就让前端按 stage 自己映射（老数据没有这一列）
        result.put("stageText", task.getStageText());
        result.put("currentCase", task.getCurrentCase());
        result.put("progress", task.getTotal() <= 0 ? 0
                : Math.min(100, Math.round(task.getDone() * 100f / task.getTotal())));
        result.put("runId", task.getRunId());
        result.put("error", task.getError());
        result.put("createdBy", task.getCreatedBy());
        result.put("createdAt", task.getCreatedAt());
        result.put("startedAt", task.getStartedAt());
        result.put("finishedAt", task.getFinishedAt());
        result.put("heartbeatAt", task.getHeartbeatAt());
        // 租约对外只暴露"有没有人接着跑"，不暴露 runner 身份（那属于运维细节）
        result.put("runnerOnline", task.getLeaseUntil() != null
                && task.getLeaseUntil().isAfter(LocalDateTime.now()));
        result.put("hint", queuedHint(task));
        return result;
    }

    /**
     * 排队中任务的提示语。
     * <p>
     * 为什么由后端给：runner 是**拉模式**，任务创建后要靠 runner 下一轮轮询才被领取，
     * 最多有约 1 分钟的空窗。这段空窗里任务就是 `queued + runnerOnline=false`，
     * 前端只能自己猜"是排队还是 runner 挂了" —— 猜错会让人反复点取消/重试。
     * 后端知道任务等了多久，由它说一句准确的话最省事。
     * <p>
     * 分档依据：计划任务每分钟跑一次，正常情况下 1 分钟内必被领取；
     * 超过 3 分钟仍没人要，基本可以判定 runner 没在跑（进程停了 / 计划任务被禁用）。
     */
    private String queuedHint(AiEvalRunTask task) {
        if (!STATUS_QUEUED.equals(task.getStatus())) {
            return null;
        }
        LocalDateTime created = task.getCreatedAt();
        long waitedSeconds = created == null ? 0
                : java.time.Duration.between(created, LocalDateTime.now()).getSeconds();
        if (waitedSeconds < 90) {
            return "任务已排队，runner 每分钟轮询一次，通常 1 分钟内会被领取";
        }
        if (waitedSeconds < 180) {
            return "已排队 " + (waitedSeconds / 60) + " 分钟仍未领取，稍等或确认 runner 进程在运行";
        }
        return "已排队超过 3 分钟未被领取：runner 很可能没在运行。"
                + "它是后端仓库的独立 Node 进程（scripts/run-eval-runner.ps1），与前端服务无关";
    }

    private int activeCaseCount() {
        try {
            Map<String, Object> active = evalCaseService.activeSetView();
            if (active != null && active.get("samples") instanceof JsonNode samples) {
                return samples.size();
            }
        } catch (RuntimeException e) {
            log.warn("读取生效用例集条数失败，按 11 估算: {}", e.getMessage());
        }
        // 读不到时给个保守值：宁可在预告里多说一点
        return 11;
    }

    private static String normalizeMode(String mode) {
        String value = mode == null ? "" : mode.trim().toLowerCase();
        if (AiEvalRunTask.MODE_AB.equals(value)) {
            return AiEvalRunTask.MODE_AB;
        }
        return AiEvalRunTask.MODE_FULL.equals(value) ? AiEvalRunTask.MODE_FULL
                : AiEvalRunTask.MODE_STRUCT;
    }

    private static boolean modeMatches(String taskMode, String requested) {
        if (requested == null || requested.isBlank()) {
            // 未声明能力的 runner：只接**不需要浏览器**的任务（struct / ab）。
            // 这样一台普通机器就能同时承担结构评测与变体 A/B；
            // full 必须由明确声明了 Chrome 的 runner 领走，否则会领到跑不完的任务。
            return !AiEvalRunTask.MODE_FULL.equals(taskMode);
        }
        return requested.equals(taskMode);
    }

    /**
     * 规则注入模式：只接受 {@code auto} / {@code off}，其余一律按 {@code auto}。
     * <p>
     * 打错一个值不该让"关掉规则"这件事静默失效 —— 那会让人以为跑了对照组，
     * 实际两臂都开着，结论直接作废。
     */
    private static String lessonModeOf(Map<String, Object> body) {
        String raw = body == null ? null : text(body.get("lessonMode"));
        if (raw == null || raw.isBlank()) {
            return AiEvalRunTask.LESSON_AUTO;
        }
        return raw.trim().toLowerCase().equals(AiEvalRunTask.LESSON_OFF)
                ? AiEvalRunTask.LESSON_OFF : AiEvalRunTask.LESSON_AUTO;
    }

    private static List<String> caseIdsOf(Map<String, Object> body) {        List<String> result = new ArrayList<>();
        if (body == null) {
            return result;
        }
        Object raw = body.get("caseIds");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && StringUtils.hasText(String.valueOf(item))) {
                    result.add(String.valueOf(item).trim());
                }
            }
        }
        return result;
    }

    private static int repeatOf(Map<String, Object> body) {
        Integer value = body == null ? null : intOrNull(body.get("repeat"));
        return value == null ? 1 : Math.max(1, Math.min(value, 10));
    }

    private String writeIds(List<String> ids) {
        try {
            return objectMapper.writeValueAsString(ids);
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<String> readIds(String json) {
        List<String> result = new ArrayList<>();
        if (!StringUtils.hasText(json)) {
            return result;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node != null && node.isArray()) {
                node.forEach(item -> result.add(item.asText()));
            }
        } catch (Exception ignored) {
            // 脏数据按全集处理，不影响任务继续
        }
        return result;
    }

    private static Integer intOrNull(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s && StringUtils.hasText(s)) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }
}

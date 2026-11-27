package com.free.eval.service;

import com.free.eval.model.document.AiEvalRunTask;
import com.free.eval.repository.AiEvalRunTaskRepository;
import com.free.eval.service.impl.EvalRunTaskServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 评测运行任务：互斥、幂等、租约。
 * <p>
 * 这三条是"把跑评测搬到页面上"能不能安全落地的全部关键：
 * <ul>
 *   <li>没有互斥 → 用户连点两次就烧两遍钱；</li>
 *   <li>没有幂等 → 手抖一次就多一条任务；</li>
 *   <li>没有租约 → runner 崩一次任务就永久卡在 running，页面永远转圈。</li>
 * </ul>
 */
class EvalRunTaskServiceTest {

    private final AiEvalRunTaskRepository repository = mock(AiEvalRunTaskRepository.class);
    private final EvalCaseService evalCaseService = mock(EvalCaseService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EvalRunTaskServiceImpl service =
            new EvalRunTaskServiceImpl(repository, evalCaseService, objectMapper);

    private void givenNoActiveTask() {
        when(repository.findByStatusIn(any())).thenReturn(List.of());
        when(repository.save(any(AiEvalRunTask.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private void givenActiveCaseSet(int count) {
        ObjectNode samples = objectMapper.createObjectNode();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("samples", buildArray(count));
        when(evalCaseService.activeSetView()).thenReturn(view);
    }

    private com.fasterxml.jackson.databind.JsonNode buildArray(int count) {
        var array = objectMapper.createArrayNode();
        for (int i = 0; i < count; i++) {
            array.addObject().put("id", "P2-G" + i);
        }
        return array;
    }

    private AiEvalRunTask queuedTask(String taskId, String mode, int repeat, String caseIdsJson,
                                     LocalDateTime createdAt) {
        AiEvalRunTask task = new AiEvalRunTask();
        task.setTaskId(taskId);
        task.setStatus("queued");
        task.setMode(mode);
        task.setRepeat(repeat);
        task.setCaseIdsJson(caseIdsJson);
        task.setTotal(11);
        task.setDone(0);
        task.setCreatedAt(createdAt);
        return task;
    }

    @Test
    void startCreatesQueuedTaskWithEstimate() {
        givenActiveCaseSet(11);
        givenNoActiveTask();

        Map<String, Object> result = service.start(Map.of("mode", "struct"), "tester");

        assertThat(result.get("status")).isEqualTo("queued");
        assertThat(result.get("total")).isEqualTo(11);
        assertThat(result.get("reused")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        Map<String, Object> estimate = (Map<String, Object>) result.get("estimate");
        assertThat(estimate.get("generations")).isEqualTo(11);
    }

    /**
     * 一次全量约 20 万 tokens：并发点两次等于烧两次钱，必须拦住。
     * <p>
     * 注意这里是**参数不同**的任务（repeat=2 vs 请求的 1）：参数相同的走幂等复用，
     * 只有真正不同的请求才该被拒。
     */
    @Test
    void rejectsWhenAnotherTaskIsRunning() {
        givenActiveCaseSet(11);
        when(repository.findByStatusIn(any())).thenReturn(List.of(
                queuedTask("other", "struct", 2, "[]", LocalDateTime.now())));

        assertThatThrownBy(() -> service.start(Map.of("mode", "struct"), "tester"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("other");
    }

    /** 即使队里那条是别的模式，也不允许并行：同一份额度是共享的 */
    @Test
    void rejectsEvenWhenRunningTaskHasDifferentMode() {
        givenActiveCaseSet(11);
        when(repository.findByStatusIn(any())).thenReturn(List.of(
                queuedTask("full-task", "full", 1, "[]", LocalDateTime.now())));

        assertThatThrownBy(() -> service.start(Map.of("mode", "struct"), "tester"))
                .isInstanceOf(IllegalStateException.class);
    }

    /**
     * 幂等：同参数 10 分钟内重复提交返回已有任务，而不是报错。
     * 用户手抖点两下不该看到红色错误，更不该烧两遍钱。
     */
    @Test
    void sameRequestWithinWindowIsReused() {
        givenActiveCaseSet(11);
        when(repository.findByStatusIn(any())).thenReturn(List.of(
                queuedTask("same", "struct", 1, "[]", LocalDateTime.now().minusMinutes(2))));

        Map<String, Object> result = service.start(Map.of("mode", "struct"), "tester");

        assertThat(result.get("taskId")).isEqualTo("same");
        assertThat(result.get("reused")).isEqualTo(true);
    }

    /** 超过幂等窗口仍是同一个任务：不新建，但也不再算"复用" —— 直接拒绝更诚实 */
    @Test
    void staleSameRequestIsStillRejected() {
        givenActiveCaseSet(11);
        when(repository.findByStatusIn(any())).thenReturn(List.of(
                queuedTask("old", "struct", 1, "[]", LocalDateTime.now().minusMinutes(30))));

        assertThatThrownBy(() -> service.start(Map.of("mode", "struct"), "tester"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void claimTakesQueuedTaskAndWritesLease() {
        AiEvalRunTask task = queuedTask("t1", "struct", 1, "[]", LocalDateTime.now());
        when(repository.findByStatusOrderByCreatedAtAsc("queued")).thenReturn(List.of(task));
        when(repository.save(any(AiEvalRunTask.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.claim("runner-a", "struct");

        assertThat(result.get("task")).isNotNull();
        assertThat(task.getStatus()).isEqualTo("running");
        assertThat(task.getLeaseOwner()).isEqualTo("runner-a");
        assertThat(task.getLeaseUntil()).isAfter(LocalDateTime.now());
    }

    /** 没任务不是错误：runner 会继续轮询，报错会让它以为配置错了 */
    @Test
    void claimReturnsNullTaskWhenNothingQueued() {
        when(repository.findByStatusOrderByCreatedAtAsc("queued")).thenReturn(List.of());
        when(repository.findByStatusIn(any())).thenReturn(List.of());

        Map<String, Object> result = service.claim("runner-a", "struct");

        assertThat(result.get("task")).isNull();
    }

    /** 租约过期才能被接管：没过期就被抢会造成两个 runner 同时跑同一条任务 */
    @Test
    void claimCanTakeOverExpiredLease() {
        AiEvalRunTask running = queuedTask("t2", "struct", 1, "[]", LocalDateTime.now());
        running.setStatus("running");
        running.setLeaseOwner("dead-runner");
        running.setLeaseUntil(LocalDateTime.now().minusMinutes(5));
        when(repository.findByStatusOrderByCreatedAtAsc("queued")).thenReturn(List.of());
        when(repository.findByStatusIn(any())).thenReturn(List.of(running));
        when(repository.save(any(AiEvalRunTask.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.claim("runner-b", "struct");

        assertThat(result.get("task")).isNotNull();
        assertThat(running.getLeaseOwner()).isEqualTo("runner-b");
    }

    @Test
    void claimSkipsTaskWithLiveLease() {
        AiEvalRunTask running = queuedTask("t3", "struct", 1, "[]", LocalDateTime.now());
        running.setStatus("running");
        running.setLeaseOwner("alive-runner");
        running.setLeaseUntil(LocalDateTime.now().plusMinutes(1));
        when(repository.findByStatusOrderByCreatedAtAsc("queued")).thenReturn(List.of());
        when(repository.findByStatusIn(any())).thenReturn(List.of(running));

        Map<String, Object> result = service.claim("runner-b", "struct");

        assertThat(result.get("task")).isNull();
    }

    /** struct 请求不抢 full 任务：那台 runner 可能没浏览器，抢了也跑不完 */
    @Test
    void structClaimDoesNotTakeFullTask() {
        AiEvalRunTask full = queuedTask("t4", "full", 1, "[]", LocalDateTime.now());
        when(repository.findByStatusOrderByCreatedAtAsc("queued")).thenReturn(List.of(full));

        Map<String, Object> result = service.claim("runner-b", "struct");

        assertThat(result.get("task")).isNull();
    }

    @Test
    void reportUpdatesProgressAndTerminalState() {
        AiEvalRunTask task = queuedTask("t5", "struct", 1, "[]", LocalDateTime.now());
        task.setStatus("running");
        task.setLeaseOwner("runner-a");
        when(repository.findByTaskId("t5")).thenReturn(Optional.of(task));
        when(repository.save(any(AiEvalRunTask.class))).thenAnswer(inv -> inv.getArgument(0));

        service.report("t5", "runner-a", Map.of("done", 4, "stage", "generate"));
        assertThat(task.getDone()).isEqualTo(4);
        assertThat(task.getStage()).isEqualTo("generate");

        service.report("t5", "runner-a", Map.of("status", "succeeded", "runId", "2026-11-24-1"));
        assertThat(task.getStatus()).isEqualTo("succeeded");
        assertThat(task.getRunId()).isEqualTo("2026-11-24-1");
        assertThat(task.getFinishedAt()).isNotNull();
        assertThat(task.getLeaseOwner()).isNull();
    }

    /** 被抢走的旧 runner 不能再改状态，否则会把新任务覆盖掉 */
    @Test
    void reportRejectsNonLeaseOwner() {
        AiEvalRunTask task = queuedTask("t6", "struct", 1, "[]", LocalDateTime.now());
        task.setStatus("running");
        task.setLeaseOwner("runner-new");
        when(repository.findByTaskId("t6")).thenReturn(Optional.of(task));

        assertThatThrownBy(() -> service.report("t6", "runner-old", Map.of("done", 1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("接管");
    }

    @Test
    void cancelTerminatesQueuedTask() {
        AiEvalRunTask task = queuedTask("t7", "struct", 1, "[]", LocalDateTime.now());
        when(repository.findByTaskId("t7")).thenReturn(Optional.of(task));
        when(repository.save(any(AiEvalRunTask.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.cancel("t7", "tester");

        assertThat(result.get("status")).isEqualTo("cancelled");
        assertThat(task.getFinishedAt()).isNotNull();
    }

    /** 终态不可再取消：报错比静默成功更诚实 */
    @Test
    void cancelRejectsFinishedTask() {
        AiEvalRunTask task = queuedTask("t8", "struct", 1, "[]", LocalDateTime.now());
        task.setStatus("succeeded");
        when(repository.findByTaskId("t8")).thenReturn(Optional.of(task));

        assertThatThrownBy(() -> service.cancel("t8", "tester"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("已结束");
    }

    @Test
    void estimateDoesNotCreateTask() {
        givenActiveCaseSet(11);

        Map<String, Object> estimate = service.estimate(List.of(), 3, null);

        assertThat(estimate.get("generations")).isEqualTo(33);
        // 必须是 Integer：JacksonConfig 会把 Long 序列化成字符串，
        // 会让 minutes 变成 "33" 而同响应的 generations 是 33，前端比较时踩坑
        assertThat(estimate.get("minutes")).isEqualTo(33);
        // 缺省 struct：单臂，不带 arms
        assertThat(estimate.get("mode")).isEqualTo(AiEvalRunTask.MODE_STRUCT);
        assertThat(estimate).doesNotContainKey("arms");
    }

    /**
     * A/B 的成本预告必须是两臂 —— 这是"点确认之前先看到花多少"的唯一依据。
     * <p>
     * 原来 {@code estimate()} 写死 {@code MODE_STRUCT}，导致 {@code estimateMap}
     * 里的 ab 分支（{@code arms=2} + note）不可达：前端传 {@code mode=ab} 拿到的仍是
     * 单臂数字，只能自己按用例数 ×2 算。而预估的意义恰恰是不用猜。
     * <p>
     * 三条断言分别锁：生成数翻倍、arms 出现、note 出现（前端要展示"为什么是两倍"）。
     */
    @Test
    void estimateForAbDoublesGenerationsAndReportsArms() {
        givenActiveCaseSet(11);

        Map<String, Object> single = service.estimate(List.of(), 1, "struct");
        Map<String, Object> ab = service.estimate(List.of(), 1, "ab");

        assertThat(single.get("generations")).isEqualTo(11);
        // 两臂各跑一遍 → 22，不是 11
        assertThat(ab.get("generations")).isEqualTo(22);
        assertThat(ab.get("arms")).isEqualTo(2);
        assertThat(ab.get("note")).asString().contains("两臂");
        assertThat(ab.get("mode")).isEqualTo(AiEvalRunTask.MODE_AB);
        // tokens / minutes 也必须是两倍口径，否则二次确认的数字是错的
        assertThat(ab.get("tokens")).isEqualTo((Integer) single.get("tokens") * 2);
        assertThat(ab.get("minutes")).isEqualTo((Integer) single.get("minutes") * 2);
    }

    /** full 模式要告诉前端"这次需要浏览器"，否则用户不知道为何跑不动 */
    @Test
    void estimateForFullFlagsBrowser() {
        givenActiveCaseSet(5);

        Map<String, Object> full = service.estimate(List.of(), 1, "full");

        assertThat(full.get("needsBrowser")).isEqualTo(true);
        assertThat(full.get("generations")).isEqualTo(5);
        assertThat(service.estimate(List.of(), 1, "struct").get("needsBrowser")).isEqualTo(false);
    }

    /** 未知 mode 按 struct 兜底（与 start / claim 的归一化口径一致），不抛错 */
    @Test
    void estimateFallsBackToStructForUnknownMode() {
        givenActiveCaseSet(4);

        Map<String, Object> typo = service.estimate(List.of(), 1, "a/b");

        assertThat(typo.get("mode")).isEqualTo(AiEvalRunTask.MODE_STRUCT);
        assertThat(typo.get("generations")).isEqualTo(4);
    }

    // ------------------------------------------------------------------ 变体 A/B

    /**
     * A/B 是**两臂**，所以总生成数翻倍。
     * <p>
     * 不翻倍的话页面进度条永远只走到一半 —— 用户会以为跑到 50% 就卡住。
     */
    @Test
    void abTaskDoublesTotalForTwoArms() {
        givenActiveCaseSet(11);
        givenNoActiveTask();

        Map<String, Object> result = service.start(
                Map.of("mode", "ab", "variantId", "v-1"), "tester");

        assertThat(result.get("mode")).isEqualTo("ab");
        assertThat(result.get("variantId")).isEqualTo("v-1");
        assertThat(result.get("total")).isEqualTo(22);   // 11 × 2 臂
        @SuppressWarnings("unchecked")
        Map<String, Object> estimate = (Map<String, Object>) result.get("estimate");
        assertThat(estimate.get("arms")).isEqualTo(2);
        // A/B 不需要浏览器，别让页面以为要 Chrome
        assertThat(estimate.get("needsBrowser")).isEqualTo(false);
    }

    /** 没给 variantId 不能建 A/B 任务：没有变体就没有"基线 vs 候选"这个对比对象 */
    @Test
    void abRequiresVariantId() {
        givenActiveCaseSet(11);
        givenNoActiveTask();

        assertThatThrownBy(() -> service.start(Map.of("mode", "ab"), "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("variantId");
    }

    /**
     * 用例数 < 5 必须拒绝。
     * <p>
     * 依据是实测：2 条用例时两臂各有输赢、完全对称，那是模型随机性而不是变体效果。
     * 门槛放服务端，任何调用方（页面 / curl / 脚本）都绕不过去。
     */
    @Test
    void abRejectsTooFewCases() {
        givenActiveCaseSet(11);
        givenNoActiveTask();

        assertThatThrownBy(() -> service.start(
                Map.of("mode", "ab", "variantId", "v-1",
                        "caseIds", List.of("P2-G01", "P2-G02")), "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("5");
    }

    /** 正好 5 条放行（门槛是 ≥5） */
    @Test
    void abAcceptsExactlyFiveCases() {
        givenActiveCaseSet(11);
        givenNoActiveTask();

        Map<String, Object> result = service.start(
                Map.of("mode", "ab", "variantId", "v-1",
                        "caseIds", List.of("P2-G01", "P2-G02", "P2-G03", "P2-G04", "P2-G05")),
                "tester");

        assertThat(result.get("total")).isEqualTo(10);   // 5 × 2 臂
    }

    /**
     * 没声明能力的 runner 只接 struct / ab，不接 full。
     * <p>
     * 这保证一台普通机器能同时干结构评测与变体 A/B，
     * 而 full（要 Chrome）必须由明确声明的 runner 领走。
     */
    @Test
    void runnerWithoutModeTakesStructAndAbButNotFull() {
        AiEvalRunTask ab = queuedTask("ab-1", "ab", 1, "[]", LocalDateTime.now());
        ab.setVariantId("v-1");
        when(repository.findByStatusOrderByCreatedAtAsc("queued")).thenReturn(List.of(ab));
        when(repository.save(any(AiEvalRunTask.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> claimed = service.claim("runner-a", null);
        assertThat(claimed.get("task")).isNotNull();

        AiEvalRunTask full = queuedTask("full-1", "full", 1, "[]", LocalDateTime.now());
        when(repository.findByStatusOrderByCreatedAtAsc("queued")).thenReturn(List.of(full));
        when(repository.findByStatusIn(any())).thenReturn(List.of());

        Map<String, Object> notClaimed = service.claim("runner-a", null);
        assertThat(notClaimed.get("task")).isNull();
    }

    /** struct 声明不会抢 ab 任务：跑两臂是另一套流程 */
    @Test
    void structClaimDoesNotTakeAbTask() {
        AiEvalRunTask ab = queuedTask("ab-2", "ab", 1, "[]", LocalDateTime.now());
        ab.setVariantId("v-1");
        when(repository.findByStatusOrderByCreatedAtAsc("queued")).thenReturn(List.of(ab));

        Map<String, Object> result = service.claim("runner-a", "struct");

        assertThat(result.get("task")).isNull();
    }
}

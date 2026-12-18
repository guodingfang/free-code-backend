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

    /**
     * 题库规模现在走 {@code activeCaseCount()}（直接查表 count），
     * 不再让调用方去数 {@code activeSetView().samples}。
     * <p>
     * <b>这个改动是修 bug 的结果</b>：原来按 {@code samples instanceof JsonNode}
     * 取长度，题库拆表后 samples 变成 {@code List<Map>}，判成"读不到"，
     * 于是任何题库规模都返回写死的 11 次预估。
     */
    private void givenActiveCaseSet(int count) {
        when(evalCaseService.activeCaseCount()).thenReturn(count);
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

        service.report("t5", "runner-a", Map.of(
                "done", 4, "stage", "generate",
                "currentCase", "C-1", "currentCaseName", "E1 基数管理",
                "stageText", "生成中 E1 基数管理（C-1）"));
        assertThat(task.getDone()).isEqualTo(4);
        assertThat(task.getStage()).isEqualTo("generate");
        assertThat(task.getCurrentCase()).isEqualTo("C-1");
        assertThat(task.getCurrentCaseName()).isEqualTo("E1 基数管理");
        assertThat(task.getStageText()).isEqualTo("生成中 E1 基数管理（C-1）");
        Map<String, Object> view = service.status("t5");
        assertThat(view.get("currentCaseName")).isEqualTo("E1 基数管理");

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

    // ---------------------------------------------------------------- 预估的真实性

    /**
     * ★ 预估必须按题库真实条数算，不能是写死的兜底值。
     * <p>
     * 实测踩到：题库 2 题，弹窗写「后端预估按 11 次估算」。11 是 activeCaseCount()
     * 读不到规模时的兜底常量，而"读不到"是因为它按 {@code samples instanceof JsonNode}
     * 取长度 —— 拆表后 samples 变成 {@code List<Map>}，永远判成读不到。
     * <p>
     * 后果：任何题库规模都显示 11 次（2 题偏大 5 倍，20 题又偏小），
     * 而界面上那句「数字偏大，仅作参考」替这个错误背了锅。
     */
    @Test
    void estimateUsesRealCaseCount() {
        givenNoActiveTask();
        givenActiveCaseSet(2);

        // estimate() 返回的就是 data 本身（扁平），不是 {estimate: {...}}
        Map<String, Object> estimate = service.estimate(null, 1, "struct");

        assertThat(estimate.get("generations")).isEqualTo(2);
        assertThat(estimate.get("minutes")).isEqualTo(2);
        assertThat(estimate.get("tokens")).isEqualTo(36_000);
        assertThat(estimate.containsKey("unknown")).isFalse();
    }

    /** 题库规模不同，预估必须跟着变（这条能直接抓出"写死常量"） */
    @Test
    void estimateScalesWithCaseCount() {
        givenNoActiveTask();
        for (int count : new int[]{1, 5, 20}) {
            givenActiveCaseSet(count);
            Map<String, Object> estimate = service.estimate(null, 1, "struct");
            assertThat(estimate.get("generations")).isEqualTo(count);
            assertThat(estimate.get("tokens")).isEqualTo(count * 18_000);
        }
    }

    /** 读不到规模时给 null + 原因，不编数字 */
    @Test
    void estimateReportsUnknownInsteadOfGuessing() {
        givenNoActiveTask();
        when(evalCaseService.activeCaseCount()).thenReturn(-1);

        Map<String, Object> estimate = service.estimate(null, 1, "struct");

        assertThat(estimate.get("generations")).isNull();
        assertThat(estimate.get("minutes")).isNull();
        assertThat(estimate.get("tokens")).isNull();
        assertThat(estimate.get("unknown")).isEqualTo(true);
        assertThat(String.valueOf(estimate.get("unknownReason"))).contains("无法预估");
    }

    /**
     * ★ 空题库：预估必须说"0 次/没有可跑的题"，不能兜成"1 次"。
     * <p>
     * 原来用 {@code Math.max(1, count)}，把 0 题兜成 1 次 ——
     * 预告说"跑 1 次"，真跑起来一条都不执行，两边说法矛盾。
     */
    @Test
    void emptyLibraryIsReportedAsEmptyNotOne() {
        givenNoActiveTask();
        givenActiveCaseSet(0);

        Map<String, Object> estimate = service.estimate(null, 1, "struct");

        assertThat(estimate.get("generations")).isEqualTo(0);
        assertThat(estimate.get("empty")).isEqualTo(true);
        assertThat(String.valueOf(estimate.get("emptyReason"))).contains("没有可跑的题");
    }

    /** 空题库也不能启动 —— 启动就会建出一个 total=0、进度条永远不动的任务 */
    @Test
    void startRejectsEmptyLibrary() {
        givenNoActiveTask();
        givenActiveCaseSet(0);

        assertThatThrownBy(() -> service.start(new LinkedHashMap<>(), "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("没有可跑的题");
    }

    /** 读不到规模也不能启动 */
    @Test
    void startRejectsUnknownCaseCount() {
        givenNoActiveTask();
        when(evalCaseService.activeCaseCount()).thenReturn(-1);

        assertThatThrownBy(() -> service.start(new LinkedHashMap<>(), "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("无法启动");
    }

    /** 显式指定 caseIds 时不查题库规模（人已经点了具体哪几条） */
    @Test
    void explicitCaseIdsSkipLibraryCount() {
        givenNoActiveTask();

        // estimate(caseIds,...) 直接给 caseIds，不再查题库规模
        Map<String, Object> est = service.estimate(List.of("C-1", "C-2", "C-3"), 2, "struct");
        assertThat(est.get("generations")).isEqualTo(6);
    }
}

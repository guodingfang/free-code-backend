package com.free.eval.service;

import com.free.eval.repository.AiEvalRunRepository;
import com.free.eval.service.impl.EvalExecutorService;
import com.free.eval.support.EvalJson;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A/B 执行的安全性。
 * <p>
 * 这里只锁一条**最重要的性质**：无论成功、失败还是中途抛异常，
 * 变体都必须被恢复成 {@code testing}。
 * <p>
 * 为什么它值得单独一个测试：{@code adopt} 会立即注入**所有**生产生成。
 * 如果流程中断而变体停在 adopted，一条没验证过的要求会永久生效 ——
 * 而且没有任何界面会显示"这里有一条来历不明的额外要求"。
 * 这是迁移时最容易在重构中丢掉的一条约束（原脚本里就是 catch + finally 两重保险）。
 */
class EvalExecutorAbSafetyTest {

    private final EvalRunTaskService taskService = mock(EvalRunTaskService.class);
    private final EvalCaseService caseService = mock(EvalCaseService.class);
    private final EvalPolicyService policyService = mock(EvalPolicyService.class);
    private final EvalAiClient aiClient = mock(EvalAiClient.class);
    private final EvalVariantClient variantClient = mock(EvalVariantClient.class);
    private final AiEvalRunRepository runRepository = mock(AiEvalRunRepository.class);
    private final EvalRenderService renderService = mock(EvalRenderService.class);

    private EvalExecutorService executor() {
        return new EvalExecutorService(taskService, caseService, policyService,
                aiClient, variantClient, renderService, false, runRepository, new EvalJson(), false);
    }

    /** 造一个"已领取的 A/B 任务"视图（claim 返回的是 {task: {...}}，这里直接给解包后的形状） */
    private Map<String, Object> claimedTask() {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("taskId", "t-ab-1");
        task.put("mode", "ab");
        task.put("variantId", "v-1");
        return task;
    }

    private void givenFiveCases() {
        StringBuilder samples = new StringBuilder("[");
        for (int i = 1; i <= 5; i++) {
            if (i > 1) {
                samples.append(',');
            }
            samples.append("{\"id\":\"P2-G0").append(i).append("\",\"prompt\":\"p").append(i).append("\"}");
        }
        samples.append(']');
        when(caseService.activeSetView()).thenReturn(
                Map.of("samples", new EvalJson().tryRead(samples.toString())));
        when(policyService.activePolicy()).thenReturn(Map.of());
    }

    @Test
    void revertsToTestingEvenWhenCandidateArmThrows() {
        givenFiveCases();
        // 生成"失败但没抛异常"：done=null —— runArm 会把它记成 failed，而不是让流程中断
        Map<String, Object> noDone = new LinkedHashMap<>();
        noDone.put("done", null);
        noDone.put("error", null);
        when(aiClient.generate(any(), anyString())).thenReturn(noDone);
        // 臂 A 的 decide(test) 正常；切到 adopt 时抛异常 —— 模拟"候选臂根本起不来"
        when(variantClient.decide(eq("v-1"), eq("test"), anyString())).thenReturn(Map.of());
        when(variantClient.decide(eq("v-1"), eq("adopt"), anyString()))
                .thenThrow(new IllegalStateException("模拟：候选臂切换失败"));

        Map<String, Object> claimed = claimedTask();
        java.lang.reflect.Method execute = null;
        try {
            execute = EvalExecutorService.class.getDeclaredMethod("executeAb", String.class, Map.class);
            execute.setAccessible(true);
            execute.invoke(executor(), "t-ab-1", claimed);
        } catch (Exception e) {
            throw new AssertionError("executeAb 不应把异常抛给调用方: " + e.getCause(), e);
        }

        // 关键断言：即使 adopt 抛了，也必须再调一次 test 把变体拉回来
        verify(variantClient, times(2)).decide(eq("v-1"), eq("test"), anyString());
        // 并且不能去调裁决（两臂都没跑完，裁决没有依据）
        verify(variantClient, never()).abResult(any(), anyString());
        // 任务要被标成失败，不能静默留在 running
        verify(taskService).report(eq("t-ab-1"), anyString(),
                org.mockito.ArgumentMatchers.argThat(body -> "failed".equals(body.get("status"))));
    }

    @Test
    void rejectsWhenFewerThanFiveCases() {
        StringBuilder samples = new StringBuilder("["); 
        for (int i = 1; i <= 3; i++) {
            if (i > 1) {
                samples.append(',');
            }
            samples.append("{\"id\":\"P2-G0").append(i).append("\"}");
        }
        samples.append(']');
        when(caseService.activeSetView()).thenReturn(
                Map.of("samples", new EvalJson().tryRead(samples.toString())));

        try {
            var m = EvalExecutorService.class.getDeclaredMethod("executeAb", String.class, Map.class);
            m.setAccessible(true);
            m.invoke(executor(), "t-ab-2", claimedTask());
        } catch (Exception e) {
            throw new AssertionError("应返回失败而不是抛异常", e);
        }

        // 用例太少时不该动变体状态（动了就是把生产生成开关拨来拨去）
        verify(variantClient, never()).decide(anyString(), anyString(), anyString());
        verify(taskService).report(eq("t-ab-2"), anyString(),
                org.mockito.ArgumentMatchers.argThat(body -> "failed".equals(body.get("status"))));
    }

    @Test
    void rejectsWhenVariantIdMissing() {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("taskId", "t-ab-3");
        task.put("mode", "ab");

        try {
            var m = EvalExecutorService.class.getDeclaredMethod("executeAb", String.class, Map.class);
            m.setAccessible(true);
            m.invoke(executor(), "t-ab-3", task);
        } catch (Exception e) {
            throw new AssertionError("应返回失败而不是抛异常", e);
        }

        verify(variantClient, never()).decide(anyString(), anyString(), anyString());
        verify(taskService).report(eq("t-ab-3"), anyString(),
                org.mockito.ArgumentMatchers.argThat(body -> "failed".equals(body.get("status"))));
    }

}

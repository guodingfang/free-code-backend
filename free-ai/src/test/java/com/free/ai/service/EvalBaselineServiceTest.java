package com.free.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.model.document.AiEvalBaseline;
import com.free.ai.repository.AiEvalBaselineRepository;
import com.free.ai.service.impl.EvalBaselineServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 结构基线的「全集校验」。
 * <p>
 * 背景（真实踩过）：用 {@code --only=P2-G09} 跑一条验证时，saveBaseline 无条件覆盖，
 * 把 11 条的整集基线换成了 1 条。后果不是报错，而是**静默**——下次全量跑时其余 10 条
 * 在基线里找不到对照，漂移比对直接跳过。这种坏数据比崩溃更危险，因为它看起来很"正常"。
 * <p>
 * 所以校验放在服务端：任何调用方（脚本 / curl / 以后的前端）都绕不过去。
 */
class EvalBaselineServiceTest {

    private final AiEvalBaselineRepository repository = mock(AiEvalBaselineRepository.class);
    private final EvalCaseService evalCaseService = mock(EvalCaseService.class);
    private final EvalBaselineServiceImpl service =
            new EvalBaselineServiceImpl(repository, evalCaseService, new ObjectMapper());

    private ObjectNode schemasOf(int count) {
        ObjectNode node = new ObjectMapper().createObjectNode();
        for (int i = 0; i < count; i++) {
            node.putObject("P2-G0" + (i + 1)).put("pageId", "p" + i);
        }
        return node;
    }

    /** 生效用例集有 total 条 */
    private void givenActiveCaseSet(int total) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", "p2-test");
        view.put("samples", schemasOf(total));
        when(evalCaseService.activeSetView()).thenReturn(view);
    }

    @Test
    void rejectsPartialRunWhenCaseSetIsLarger() {
        givenActiveCaseSet(11);
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.save("run-1", "p2-test", "2026-11-23T00:00:00Z",
                schemasOf(1), 1, false, "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能覆盖整集基线")
                // 提示里要带上「会导致多少条漂移比对失效」，否则看日志的人不知道该多严重
                .hasMessageContaining("10");

        verify(repository, never()).save(any());
    }

    @Test
    void savesFullRun() {
        givenActiveCaseSet(11);
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());
        when(repository.save(any(AiEvalBaseline.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.save("run-2", "p2-test", "2026-11-23T00:00:00Z",
                schemasOf(11), 11, false, "tester");

        assertThat(result.get("caseCount")).isEqualTo(11);
        assertThat(result.get("created")).isEqualTo(true);
    }

    /**
     * 全量跑时某条用例模型报错、拿不到结构，仍然是全量运行 —— 必须允许保存。
     * <p>
     * 判据是「本次运行的用例数」而不是「成功产出几条 schema」。
     */
    @Test
    void savesFullRunEvenWhenSomeCasesProducedNoSchema() {
        givenActiveCaseSet(11);
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());
        when(repository.save(any(AiEvalBaseline.class))).thenAnswer(inv -> inv.getArgument(0));

        // 跑了 11 条，只有 9 条产出结构
        Map<String, Object> result = service.save("run-3", "p2-test", "2026-11-23T00:00:00Z",
                schemasOf(9), 11, false, "tester");

        assertThat(result.get("caseCount")).isEqualTo(9);
    }

    @Test
    void allowPartialBypassesCheck() {
        givenActiveCaseSet(11);
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());
        when(repository.save(any(AiEvalBaseline.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.save("run-4", "p2-test", "2026-11-23T00:00:00Z",
                schemasOf(1), 1, true, "tester");

        assertThat(result.get("caseCount")).isEqualTo(1);
    }

    /** 没传 expectedCaseCount（老调用方）时不校验，避免升级脚本前全部失败 */
    @Test
    void skipsCheckWhenExpectedCountMissing() {
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());
        when(repository.save(any(AiEvalBaseline.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.save("run-5", "p2-test", "2026-11-23T00:00:00Z",
                schemasOf(1), null, false, "tester");

        assertThat(result.get("caseCount")).isEqualTo(1);
    }

    /** 库是空的（还没有生效用例集）时放行，否则空库连第一条基线都建不了 */
    @Test
    void skipsCheckWhenNoActiveCaseSet() {
        when(evalCaseService.activeSetView()).thenReturn(null);
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());
        when(repository.save(any(AiEvalBaseline.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.save("run-6", null, "2026-11-23T00:00:00Z",
                schemasOf(1), 1, false, "tester");

        assertThat(result.get("caseCount")).isEqualTo(1);
    }

    @Test
    void rejectsEmptySchemas() {
        assertThatThrownBy(() -> service.save("run-7", "p2-test", "2026-11-23T00:00:00Z",
                schemasOf(0), 11, false, "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schemas");
    }
}

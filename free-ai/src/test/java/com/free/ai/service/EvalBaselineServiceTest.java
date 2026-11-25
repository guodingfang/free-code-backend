package com.free.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.model.document.AiEvalBaseline;
import com.free.ai.repository.AiEvalBaselineRepository;
import com.free.ai.service.impl.EvalBaselineServiceImpl;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Sort;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 结构基线的「子集运行合并」。
 * <p>
 * 背景（真实踩过）：用 {@code --only=P2-G09} 跑一条验证时，saveBaseline 无条件覆盖，
 * 把 11 条的整集基线换成了 1 条。后果不是报错，而是**静默**——下次全量跑时其余 10 条
 * 在基线里找不到对照，漂移比对直接跳过。这种坏数据比崩溃更危险，因为它看起来很"正常"。
 * <p>
 * 第一版修法是「子集直接拒绝保存」。它能防住误用，但有两个问题：调试跑本身是合法需求；
 * 而且已经被污染的历史数据不会因此恢复。现在改为按 caseId **合并**：
 * 跑一条就只更新那一条，其余用例的参照原样保留。
 */
class EvalBaselineServiceTest {

    private final AiEvalBaselineRepository repository = mock(AiEvalBaselineRepository.class);
    private final EvalCaseService evalCaseService = mock(EvalCaseService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EvalBaselineServiceImpl service =
            new EvalBaselineServiceImpl(repository, evalCaseService, objectMapper);

    private ObjectNode schemasOf(int count) {
        ObjectNode node = objectMapper.createObjectNode();
        for (int i = 0; i < count; i++) {
            node.putObject("P2-G" + String.format("%02d", i + 1)).put("pageId", "p" + i);
        }
        return node;
    }

    /** 生效用例集有 total 条 */
    private void givenActiveCaseSet(int total) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", "p2-test");
        // 必须是 JsonNode：服务端用 samples.size() 数条数
        view.put("samples", schemasOf(total));
        when(evalCaseService.activeSetView()).thenReturn(view);
    }

    /**
     * 排好序的基线列表：第一条是**本次要保存的 runId**（真实库里它会排在最前），
     * 第二条是真正的前一份。
     * <p>
     * 必须放这一条，否则测试"通过"了却根本没测到排除自己的逻辑。
     */
    private void givenBaselines(String selfRunId, String previousRunId, int previousCount) {
        AiEvalBaseline self = new AiEvalBaseline();
        self.setRunId(selfRunId);
        self.setSchemasJson(objectMapper.createObjectNode().toString());
        self.setCaseCount(0);
        AiEvalBaseline previous = new AiEvalBaseline();
        previous.setRunId(previousRunId);
        previous.setSchemasJson(schemasOf(previousCount).toString());
        previous.setCaseCount(previousCount);
        when(repository.findAll(any(Sort.class))).thenReturn(List.of(self, previous));
    }

    private void saveSucceeds() {
        when(repository.save(any(AiEvalBaseline.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    /**
     * 子集运行：只更新本次产出的那一条，其余 10 条从上一份基线继承。
     * 这是本类最核心的断言 —— 早期版本在这里抛异常，现在必须能保存且条数不缩水。
     */
    @Test
    void mergesPartialRunIntoPreviousBaseline() {
        givenActiveCaseSet(11);
        givenBaselines("run-subset", "run-prev", 11);
        saveSucceeds();
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());

        ObjectNode partial = objectMapper.createObjectNode();
        partial.putObject("P2-G09").put("pageId", "changed");

        Map<String, Object> result = service.save("run-subset", "p2-test", "2026-11-24T00:00:00Z",
                partial, 1, false, "tester");

        // 基线仍是 11 条（不是 1 条），且 P2-G09 被这次的结果覆盖
        assertThat(result.get("caseCount")).isEqualTo(11);
        assertThat(result.get("thisRunCaseCount")).isEqualTo(1);
        assertThat(result.get("wholeRun")).isEqualTo(false);
        assertThat(result.get("mergedFromRunId")).isEqualTo("run-prev");

        ArgumentCaptor<AiEvalBaseline> captor = ArgumentCaptor.forClass(AiEvalBaseline.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getCaseCount()).isEqualTo(11);
        assertThat(captor.getValue().getMergedFromRunId()).isEqualTo("run-prev");
        assertThat(captor.getValue().getSchemasJson())
                .contains("P2-G01")
                .contains("changed");
    }

    /** 库是空的（第一次就是子集跑）：没有可合并的上一份，就存这几条 */
    @Test
    void savesSubsetWhenNoPreviousBaseline() {
        givenActiveCaseSet(11);
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());
        when(repository.findAll(any(Sort.class))).thenReturn(List.of());
        saveSucceeds();

        Map<String, Object> result = service.save("run-first", "p2-test", "2026-11-24T00:00:00Z",
                schemasOf(1), 1, false, "tester");

        assertThat(result.get("caseCount")).isEqualTo(1);
        assertThat(result.get("mergedFromRunId")).isNull();
    }

    /** 全量运行：整体替换，不合并 */
    @Test
    void replacesWholeBaselineOnFullRun() {
        givenActiveCaseSet(11);
        givenBaselines("run-full", "run-prev", 11);
        saveSucceeds();
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());

        Map<String, Object> result = service.save("run-full", "p2-test", "2026-11-24T00:00:00Z",
                schemasOf(11), 11, false, "tester");

        assertThat(result.get("caseCount")).isEqualTo(11);
        assertThat(result.get("wholeRun")).isEqualTo(true);
        assertThat(result.get("mergedFromRunId")).isNull();
    }

    /**
     * 全量跑时某条用例模型报错、拿不到结构，仍然是全量运行 —— 必须整体替换。
     * <p>
     * 判据是「本次运行的用例数」而不是「成功产出几条 schema」。
     */
    @Test
    void treatsRunAsWholeEvenWhenSomeCasesProducedNoSchema() {
        givenActiveCaseSet(11);
        saveSucceeds();
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());

        Map<String, Object> result = service.save("run-3", "p2-test", "2026-11-24T00:00:00Z",
                schemasOf(9), 11, false, "tester");

        // 只剩 9 条：这是"全量跑但有 2 条失败"，不是"子集跑"
        assertThat(result.get("caseCount")).isEqualTo(9);
        assertThat(result.get("wholeRun")).isEqualTo(true);
    }

    /** 没传 expectedCaseCount（老调用方）时按全量处理，避免升级脚本前全部走合并 */
    @Test
    void treatsMissingExpectedCountAsWholeRun() {
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());
        saveSucceeds();

        Map<String, Object> result = service.save("run-5", "p2-test", "2026-11-24T00:00:00Z",
                schemasOf(1), null, false, "tester");

        assertThat(result.get("caseCount")).isEqualTo(1);
        assertThat(result.get("wholeRun")).isEqualTo(true);
    }

    /** 库里没有生效用例集时无从判断，按全量处理（否则空库连第一条基线都建不了） */
    @Test
    void treatsUnknownCaseSetAsWholeRun() {
        when(evalCaseService.activeSetView()).thenReturn(null);
        when(repository.findByRunId(anyString())).thenReturn(Optional.empty());
        saveSucceeds();

        Map<String, Object> result = service.save("run-6", null, "2026-11-24T00:00:00Z",
                schemasOf(1), 1, false, "tester");

        assertThat(result.get("caseCount")).isEqualTo(1);
        assertThat(result.get("wholeRun")).isEqualTo(true);
    }

    @Test
    void rejectsEmptySchemas() {
        assertThatThrownBy(() -> service.save("run-7", "p2-test", "2026-11-24T00:00:00Z",
                schemasOf(0), 11, false, "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schemas");
    }
}

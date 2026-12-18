package com.free.eval.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.eval.model.document.AiEvalCase;
import com.free.eval.model.document.AiEvalCaseSet;
import com.free.eval.repository.AiEvalCaseRepository;
import com.free.eval.repository.AiEvalCaseSetRepository;
import com.free.eval.support.EvalCaseNames;
import com.free.eval.service.impl.EvalCaseServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 题库：版本 + 题目（拆表后）。
 * <p>
 * 与旧测试的差别：不再验证"samplesJson 这坨字符串怎么写"，
 * 而是验证**题目粒度**的行为 —— 增删改、启用/禁用、版本归属。
 */
class EvalCaseServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AiEvalCaseSetRepository setRepository = mock(AiEvalCaseSetRepository.class);
    private final AiEvalCaseRepository caseRepository = mock(AiEvalCaseRepository.class);

    /** 内存里的表，模拟仓储行为 */
    private final Map<String, AiEvalCaseSet> sets = new LinkedHashMap<>();
    private final Map<String, AiEvalCase> cases = new LinkedHashMap<>();
    /** 删题后通知 free-ai 解绑候选；本测试不关心回调，mock 掉即可 */
    private final com.free.eval.client.CandidateUnlinkClient unlinkClient =
            mock(com.free.eval.client.CandidateUnlinkClient.class);

    private EvalCaseServiceImpl service() {
        when(setRepository.findByVersion(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(sets.get(inv.getArgument(0))));
        when(setRepository.findFirstByActiveTrueOrderByUpdatedAtDesc())
                .thenAnswer(inv -> sets.values().stream()
                        .filter(s -> Boolean.TRUE.equals(s.getActive()))
                        .findFirst());
        when(setRepository.findAllByOrderByCreatedAtDesc())
                .thenAnswer(inv -> new ArrayList<>(sets.values()));
        when(setRepository.save(any(AiEvalCaseSet.class))).thenAnswer(inv -> {
            AiEvalCaseSet set = inv.getArgument(0);
            if (set.getId() == null) {
                set.setId("set-" + (sets.size() + 1));
            }
            sets.put(set.getVersion(), set);
            return set;
        });

        when(caseRepository.findById(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(cases.get(inv.getArgument(0))));
        when(caseRepository.findBySetVersionOrderByIdAsc(anyString()))
                .thenAnswer(inv -> cases.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getSetVersion()))
                        .toList());
        when(caseRepository.findBySetVersionAndStatusOrderByIdAsc(anyString(), anyString()))
                .thenAnswer(inv -> cases.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getSetVersion()))
                        .filter(c -> inv.getArgument(1).equals(c.getStatus()))
                        .toList());
        when(caseRepository.countBySetVersion(anyString()))
                .thenAnswer(inv -> cases.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getSetVersion())).count());
        when(caseRepository.countBySetVersionAndStatus(anyString(), anyString()))
                .thenAnswer(inv -> cases.values().stream()
                        .filter(c -> inv.getArgument(0).equals(c.getSetVersion()))
                        .filter(c -> inv.getArgument(1).equals(c.getStatus())).count());
        when(caseRepository.save(any(AiEvalCase.class))).thenAnswer(inv -> {
            AiEvalCase item = inv.getArgument(0);
            cases.put(item.getId(), item);
            return item;
        });
        org.mockito.Mockito.doAnswer(inv -> {
            cases.remove((String) inv.getArgument(0));
            return null;
        }).when(caseRepository).deleteById(anyString());

        return new EvalCaseServiceImpl(setRepository, caseRepository, MAPPER, unlinkClient);
    }

    private void givenSet(String version, boolean active) {
        AiEvalCaseSet set = new AiEvalCaseSet();
        set.setId("set-" + version);
        set.setVersion(version);
        set.setActive(active);
        sets.put(version, set);
    }

    private static com.fasterxml.jackson.databind.JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ 版本

    /** 没有生效题库时返回空视图，而不是 null 或抛错 —— "还没建题库"是正常状态 */
    @Test
    void emptyWhenNoActiveSet() {
        Map<String, Object> view = service().activeSetView();
        assertThat(view.get("version")).isNull();
        assertThat(view.get("active")).isEqualTo(false);
        assertThat((List<?>) view.get("samples")).isEmpty();
        assertThat(view.get("note")).asString().contains("未建题库");
    }

    @Test
    void createSetAndActivate() {
        EvalCaseService service = service();
        service.createSet("v1", "初版", "admin", true);
        service.createSet("v2", "第二版", "admin", true);

        // 只有一个生效
        assertThat(sets.get("v1").getActive()).isEqualTo(false);
        assertThat(sets.get("v2").getActive()).isEqualTo(true);
        assertThat(service.activeSetView().get("version")).isEqualTo("v2");
    }

    // ------------------------------------------------------------------ 题目

    /** 新增题目：id 自动生成，默认 active */
    @Test
    void upsertCreatesCaseWithDefaults() {
        EvalCaseService service = service();
        service.createSet("v1", null, "admin", true);

        Map<String, Object> row = service.upsertCase("v1", json("""
                {"prompt": "做一个持仓明细页，按交易单元和日期查询",
                 "expect": {"requiredTypes": ["TablePro"], "maxErrors": 0}}
                """), "admin");

        assertThat(row.get("id")).asString().startsWith("C-");
        assertThat(row.get("status")).isEqualTo(AiEvalCase.STATUS_ACTIVE);
        assertThat(row.get("source")).isEqualTo(AiEvalCase.SOURCE_MANUAL);
        // 没给名字时用需求前 20 字兜底，避免列表里全是空标题
        assertThat(row.get("name")).asString().contains("做一个持仓明细页");
    }

    /** 历史题目 name 为空时，读取视图也要给出兜底名（与回归页/健康度同一套命名） */
    @Test
    void legacyCaseWithoutNameFallsBackToPrompt() {
        AiEvalCase legacy = new AiEvalCase();
        legacy.setId("C-OLD");
        legacy.setSetVersion("v1");
        legacy.setStatus(AiEvalCase.STATUS_ACTIVE);
        String prompt = "做一个持仓明细页，按交易单元和日期查询，只放筛选条件和明细表";
        legacy.setPrompt(prompt);
        cases.put("C-OLD", legacy);

        Map<String, Object> row = service().caseDetail("C-OLD");

        assertThat(row.get("name")).isEqualTo(EvalCaseNames.of(null, prompt));
    }

    /** 同 id 再保存 = 覆盖，不产生第二条 */
    @Test
    void upsertSameIdOverwrites() {
        EvalCaseService service = service();
        service.createSet("v1", null, "admin", true);
        Map<String, Object> first = service.upsertCase("v1", json("""
                {"id": "C-1", "prompt": "做一个表格页", "expect": {"maxErrors": 0}}
                """), "admin");
        assertThat(first.get("id")).isEqualTo("C-1");

        service.upsertCase("v1", json("""
                {"id": "C-1", "prompt": "改过的需求", "expect": {"maxErrors": 0}}
                """), "admin");

        assertThat(cases).hasSize(1);
        assertThat(cases.get("C-1").getPrompt()).isEqualTo("改过的需求");
    }

    /** 版本不存在时不能静默建一个 —— 题目的版本归属必须明确 */
    @Test
    void upsertRequiresExistingSet() {
        assertThatThrownBy(() -> service().upsertCase("nope", json("""
                {"prompt": "做一个表格页"}
                """), "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("题库版本不存在");
    }

    /** 禁用题目：不参与评测（samples 里没有），但仍留在库里供历史 run 对上 */
    @Test
    void disabledCaseStaysButIsNotEvaluated() {
        EvalCaseService service = service();
        service.createSet("v1", null, "admin", true);
        service.upsertCase("v1", json("""
                {"id": "C-1", "prompt": "做一个表格页", "expect": {"maxErrors": 0}}
                """), "admin");

        service.setCaseStatus("C-1", AiEvalCase.STATUS_DISABLED, "admin");

        Map<String, Object> view = service.activeSetView();
        assertThat((List<?>) view.get("samples")).isEmpty();
        assertThat(view.get("totalCases")).isEqualTo(1L);
        // 题目本身还在
        assertThat(cases).containsKey("C-1");
        assertThat(cases.get("C-1").getStatus()).isEqualTo(AiEvalCase.STATUS_DISABLED);
    }

    @Test
    void rejectsUnknownStatus() {
        EvalCaseService service = service();
        service.createSet("v1", null, "admin", true);
        service.upsertCase("v1", json("""
                {"id": "C-1", "prompt": "做一个表格页"}
                """), "admin");
        assertThatThrownBy(() -> service.setCaseStatus("C-1", "archived", "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("active / disabled");
    }

    /** 删除题目后版本计数跟着降 —— 否则列表上的数字会长期对不上 */
    @Test
    void deleteCaseUpdatesCount() {
        EvalCaseService service = service();
        service.createSet("v1", null, "admin", true);
        service.upsertCase("v1", json("""
                {"id": "C-1", "prompt": "做一个表格页"}
                """), "admin");
        service.upsertCase("v1", json("""
                {"id": "C-2", "prompt": "做一个图表页"}
                """), "admin");

        service.deleteCase("C-1", "admin");

        assertThat(cases).hasSize(1);
        assertThat(sets.get("v1").getCaseCount()).isEqualTo(1);
    }

    /** 允许删光：题库为空是合法状态，执行器会返回 0 样本 */
    @Test
    void allowsEmptyCaseSet() {
        EvalCaseService service = service();
        service.createSet("v1", null, "admin", true);
        service.upsertCase("v1", json("{\"id\": \"C-1\", \"prompt\": \"x\"}"), "admin");
        service.deleteCase("C-1", "admin");
        assertThat(cases).isEmpty();
        assertThat(service.activeSetView().get("sampleCount")).isEqualTo(0);
    }

    @Test
    void rejectsDeleteUnknownCase() {
        assertThatThrownBy(() -> service().deleteCase("nope", "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("题目不存在");
    }

    // ------------------------------------------------------------------ expect

    /** expectNotes 要能存能读 —— 它是"这条断言凭什么"的唯一记录 */
    @Test
    void storesExpectNotesAndProvenance() {
        EvalCaseService service = service();
        service.createSet("v1", null, "admin", true);
        service.upsertCase("v1", json("""
                {"id": "C-1", "prompt": "做一个表格页",
                 "expect": {"forbiddenTypes": ["Button"], "maxErrors": 0},
                 "expectNotes": {"forbiddenTypes": "AI 初稿有 3 个 Button，人删光了"},
                 "source": "sample",
                 "provenance": {"sampleId": "S-1", "candidateId": "K-1"}}
                """), "admin");

        Map<String, Object> row = service.caseDetail("C-1");
        assertThat(row.get("source")).isEqualTo(AiEvalCase.SOURCE_SAMPLE);
        assertThat(row.get("expectNotes").toString()).contains("人删光了");
        assertThat(row.get("provenance").toString()).contains("S-1");
    }

    @Test
    void rejectsUnknownCaseOnStatusChange() {
        assertThatThrownBy(() -> service().setCaseStatus("nope", "active", "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("题目不存在");
    }
}

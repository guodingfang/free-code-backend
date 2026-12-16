package com.free.ai.service;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.service.impl.QualityAdoptionServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.List;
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
 * 采用率回写：定位优先级与"不降级"原则。
 * <p>
 * 编辑器里的 AI 助手走 free-agent，前端只拿得到 Agent 的 {@code runId}。
 * 所以定位链是 traceId（=Agent runId）→ messageId → conversationId，
 * 精度从高到低；**传了高精度的就不许降级**——降级会把采用结果挂到另一次生成上，
 * 数据看起来是对的，比不记录更糟。
 */
class QualityAdoptionServiceTest {

    private final AiGenMetricRepository repository = mock(AiGenMetricRepository.class);
    /** 采集是旁路：这里 mock 掉，本用例只关心采纳回写本身 */
    private final com.free.ai.service.SampleCaptureService captureService =
            mock(com.free.ai.service.SampleCaptureService.class);
    /** 本次用到的记忆 title 解析：也是旁路，mock 掉 */
    private final MemoryUsageService memoryUsageService = mock(MemoryUsageService.class);
    private final QualityAdoptionServiceImpl service =
            new QualityAdoptionServiceImpl(repository, captureService, memoryUsageService);

    private AiGenMetric metric(String traceId, String messageId) {
        AiGenMetric item = new AiGenMetric();
        item.setTraceId(traceId);
        item.setMessageId(messageId);
        item.setConversationId("conv-1");
        item.setOutcome(AiGenMetric.OUTCOME_SUCCESS);
        return item;
    }

    @Test
    void matchesByTraceIdFirst() {
        AiGenMetric stored = metric("agent-run-1", "msg-1");
        when(repository.findByTraceIdOrderByCreatedAtDesc("agent-run-1"))
                .thenReturn(List.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.report(Map.of(
                "traceId", "agent-run-1", "action", "asIs"));

        assertThat(result.get("updated")).isEqualTo(true);
        assertThat(stored.getAdoption()).isEqualTo(AiGenMetric.ADOPTION_AS_IS);
    }

    /** 前端直接传 Agent 的 runId 也要能用：不必让它多记一个字段名 */
    @Test
    void acceptsRunIdAsTraceIdAlias() {
        AiGenMetric stored = metric("agent-run-2", "msg-2");
        when(repository.findByTraceIdOrderByCreatedAtDesc("agent-run-2"))
                .thenReturn(List.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.report(Map.of(
                "runId", "agent-run-2", "action", "edited", "editedRatio", 0.3));

        assertThat(result.get("updated")).isEqualTo(true);
        assertThat(stored.getAdoption()).isEqualTo(AiGenMetric.ADOPTION_EDITED);
        assertThat(stored.getEditedRatio()).isEqualTo(0.3);
    }

    /**
     * 一次 Agent 运行可能产出多条观测（plan / generate / repair），
     * 用户采纳的是最后一版页面 → 必须取最近一条。
     */
    @Test
    void takesLatestMetricOfSameTrace() {
        AiGenMetric latest = metric("agent-run-3", "msg-latest");
        AiGenMetric older = metric("agent-run-3", "msg-older");
        when(repository.findByTraceIdOrderByCreatedAtDesc("agent-run-3"))
                .thenReturn(List.of(latest, older));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        service.report(Map.of("traceId", "agent-run-3", "action", "asIs"));

        assertThat(latest.getAdoption()).isEqualTo(AiGenMetric.ADOPTION_AS_IS);
        assertThat(older.getAdoption()).isNull();
    }

    /** 传了 traceId 却没命中：不许退化成 conversationId */
    @Test
    void doesNotFallBackWhenTraceIdMisses() {
        when(repository.findByTraceIdOrderByCreatedAtDesc(anyString())).thenReturn(List.of());

        Map<String, Object> result = service.report(Map.of(
                "traceId", "unknown", "conversationId", "conv-1", "action", "asIs"));

        assertThat(result.get("updated")).isEqualTo(false);
        assertThat(result.get("reason")).isEqualTo("not_found");
        verify(repository, never()).save(any());
    }

    @Test
    void fallsBackToMessageId() {
        AiGenMetric stored = metric(null, "msg-9");
        when(repository.findFirstByMessageId("msg-9")).thenReturn(Optional.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.report(Map.of(
                "messageId", "msg-9", "action", "discarded"));

        assertThat(result.get("updated")).isEqualTo(true);
        assertThat(stored.getAdoption()).isEqualTo(AiGenMetric.ADOPTION_DISCARDED);
    }

    @Test
    void fallsBackToConversation() {
        AiGenMetric stored = metric(null, "msg-10");
        when(repository.findByConversationIdOrderByCreatedAtDesc("conv-1"))
                .thenReturn(List.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.report(Map.of(
                "conversationId", "conv-1", "action", "asIs"));

        assertThat(result.get("updated")).isEqualTo(true);
    }

    /** 非 edited 时清空 editedRatio：用户先改后原样保存，留着旧比例会让均值失真 */
    @Test
    void clearsEditedRatioWhenActionIsNotEdited() {
        AiGenMetric stored = metric("t", "m");
        stored.setEditedRatio(0.8);
        when(repository.findByTraceIdOrderByCreatedAtDesc("t")).thenReturn(List.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        service.report(Map.of("traceId", "t", "action", "asIs"));

        assertThat(stored.getEditedRatio()).isNull();
    }

    /** editedRatio 越界要夹取：前端可能传百分比 12 而不是 0.12 */
    @Test
    void clampsEditedRatio() {
        AiGenMetric stored = metric("t2", "m2");
        when(repository.findByTraceIdOrderByCreatedAtDesc("t2")).thenReturn(List.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        service.report(Map.of("traceId", "t2", "action", "edited", "editedRatio", 12));

        assertThat(stored.getEditedRatio()).isEqualTo(1.0);
    }

    @Test
    void rejectsUnknownAction() {
        assertThatThrownBy(() -> service.report(Map.of("traceId", "t", "action", "used")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("action");
    }

    /** 没命中也要回传 action：前端不需要知道匹配细节就能展示"已记录" */
    @Test
    void echoesActionWhenNotFound() {
        when(repository.findByTraceIdOrderByCreatedAtDesc(anyString())).thenReturn(List.of());

        Map<String, Object> result = service.report(Map.of(
                "traceId", "x", "action", "edited"));

        assertThat(result.get("adoption")).isEqualTo("edited");
    }

    // ------------------------------------------------------------------
    // 字段改名（assistantMessageId → messageId）相关的三条
    // ------------------------------------------------------------------

    /**
     * 旧名仍要能命中 —— 输入容忍。
     * <p>
     * 为什么值得单测：改名是前后端要一起动的，部署有窗口期；
     * 而且旧文档/第三方脚本可能还写着 {@code assistantMessageId}。
     * 容忍成本只有一行，代价是丢一次上报（数据静默变少，查不出来）。
     */
    @Test
    void acceptsLegacyAssistantMessageIdName() {
        AiGenMetric stored = metric(null, "msg-legacy");
        when(repository.findFirstByMessageId("msg-legacy")).thenReturn(Optional.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.report(Map.of(
                "assistantMessageId", "msg-legacy", "action", "asIs"));

        assertThat(result.get("updated")).isEqualTo(true);
        assertThat(stored.getAdoption()).isEqualTo(AiGenMetric.ADOPTION_AS_IS);
    }

    /**
     * 传了 messageId 却没命中 → 不许退化成 conversationId。
     * <p>
     * 这是采用率错位的唯一根源：一次会话里有多次生成，
     * 降级到"该会话最近一条"会把"用户对第 3 次点应用"记到第 5 次头上。
     * 数据看着有，其实全错，而且库里查不出来。
     */
    @Test
    void doesNotFallBackToConversationWhenMessageIdMisses() {
        when(repository.findFirstByMessageId("msg-unknown")).thenReturn(Optional.empty());
        when(repository.findByConversationIdOrderByCreatedAtDesc(anyString()))
                .thenReturn(List.of(metric(null, "msg-other")));

        Map<String, Object> result = service.report(Map.of(
                "messageId", "msg-unknown", "conversationId", "conv-1", "action", "asIs"));

        assertThat(result.get("updated")).isEqualTo(false);
        assertThat(result.get("reason")).isEqualTo("not_found");
        verify(repository, never()).save(any());
    }

    /** 响应字段用新名：前端按 messageId 读，不能拿不到自己刚传的值 */
    @Test
    void responseUsesNewFieldName() {
        AiGenMetric stored = metric(null, "msg-resp");
        when(repository.findFirstByMessageId("msg-resp")).thenReturn(Optional.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.report(Map.of(
                "messageId", "msg-resp", "action", "asIs"));

        assertThat(result.get("messageId")).isEqualTo("msg-resp");
        assertThat(result).doesNotContainKey("assistantMessageId");
    }

    // ------------------------------------------------------------------
    // 「本次参考了哪几条记忆」：adoption 响应新增 memories
    // ------------------------------------------------------------------

    /**
     * 本次生成注入了记忆 → 响应要把它们的标题带回给前端。
     * <p>
     * 这是"记忆被看见"最直接的位置：用户保存页面时顺手就能看到
     * "本次参考了 2 条记忆"，而不是去另一个页面翻统计。
     */
    @Test
    void returnsMemoriesUsedByThisGeneration() {
        AiGenMetric stored = metric(null, "msg-mem");
        stored.setLessonIds(List.of("I-1", "I-2"));
        when(repository.findFirstByMessageId("msg-mem")).thenReturn(Optional.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));
        when(memoryUsageService.resolve(List.of("I-1", "I-2"))).thenReturn(List.of(
                Map.of("id", "I-1", "title", "ChartPro 没有 legendPosition", "kind", "UNKNOWN_PROP"),
                Map.of("id", "I-2", "title", "数据组件必须绑定数据源", "kind", "DATA_BINDING")));

        Map<String, Object> result = service.report(Map.of(
                "messageId", "msg-mem", "action", "asIs"));

        assertThat(result.get("memories")).isInstanceOf(List.class);
        List<?> memories = (List<?>) result.get("memories");
        assertThat(memories).hasSize(2);
        assertThat(String.valueOf(result.get("memories")))
                .contains("legendPosition").contains("绑定数据源");
    }

    /** 没有注入记忆 → 空列表（字段仍在，前端不用判字段存在性） */
    @Test
    void memoriesIsEmptyWhenNoLessonInjected() {
        AiGenMetric stored = metric(null, "msg-nolesson");
        when(repository.findFirstByMessageId("msg-nolesson")).thenReturn(Optional.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.report(Map.of(
                "messageId", "msg-nolesson", "action", "asIs"));

        assertThat(result).containsKey("memories");
        assertThat((List<?>) result.get("memories")).isEmpty();
    }

    /** 没命中埋点 → memories 也是空列表（分支一致性） */
    @Test
    void memoriesIsEmptyWhenMetricNotFound() {
        when(repository.findByTraceIdOrderByCreatedAtDesc(anyString())).thenReturn(List.of());

        Map<String, Object> result = service.report(Map.of(
                "traceId", "nope", "action", "asIs"));

        assertThat(result).containsKey("memories");
        assertThat((List<?>) result.get("memories")).isEmpty();
    }
}

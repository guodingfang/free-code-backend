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
 * 所以定位链是 traceId（=Agent runId）→ assistantMessageId → conversationId，
 * 精度从高到低；**传了高精度的就不许降级**——降级会把采用结果挂到另一次生成上，
 * 数据看起来是对的，比不记录更糟。
 */
class QualityAdoptionServiceTest {

    private final AiGenMetricRepository repository = mock(AiGenMetricRepository.class);
    private final QualityAdoptionServiceImpl service = new QualityAdoptionServiceImpl(repository);

    private AiGenMetric metric(String traceId, String messageId) {
        AiGenMetric item = new AiGenMetric();
        item.setTraceId(traceId);
        item.setAssistantMessageId(messageId);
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
        when(repository.findFirstByAssistantMessageId("msg-9")).thenReturn(Optional.of(stored));
        when(repository.save(any(AiGenMetric.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.report(Map.of(
                "assistantMessageId", "msg-9", "action", "discarded"));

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
}

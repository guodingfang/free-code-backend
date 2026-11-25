package com.free.eval.service;

import com.free.eval.model.document.AiEvalPolicy;
import com.free.eval.repository.AiEvalPolicyRepository;
import com.free.eval.service.impl.EvalPolicyServiceImpl;
import org.junit.jupiter.api.Test;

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
 * 质量判据的存库与校验。
 * <p>
 * 核心目的：判据在库里，不在代码里 —— 改判据不用改代码，且每次评测能记下用的是哪一版。
 * 这里锁住两条「宁可报错也不产出假数据」的规则：
 * <ol>
 *   <li>{@code usableChecks} 为空时拒绝保存：空表意味着任何结果都算可用，通过率恒 100%，比没有判据更危险；</li>
 *   <li>库为空时返回 bootstrap 默认值**且标明来源**，否则「为什么改库不生效」无法排查。</li>
 * </ol>
 */
class EvalPolicyServiceTest {

    private final AiEvalPolicyRepository repository = mock(AiEvalPolicyRepository.class);
    private final EvalPolicyServiceImpl service = new EvalPolicyServiceImpl(repository);

    @Test
    void bootstrapWhenDatabaseIsEmpty() {
        when(repository.findFirstByActiveTrueOrderByUpdatedAtDesc()).thenReturn(Optional.empty());

        Map<String, Object> policy = service.activePolicy();

        assertThat(policy.get("source")).isEqualTo("bootstrap");
        assertThat(policy.get("version")).isEqualTo("bootstrap");
        // 兜底值必须是一份能用的判据，否则新环境直接跑不起来
        @SuppressWarnings("unchecked")
        List<String> checks = (List<String>) policy.get("usableChecks");
        assertThat(checks).contains("validated", "errors", "hasDataSource");
        assertThat(policy.get("note")).asString().contains("库");
    }

    @Test
    void readsActivePolicyFromDatabase() {
        AiEvalPolicy stored = new AiEvalPolicy();
        stored.setId("p1");
        stored.setVersion("policy-test");
        stored.setActive(Boolean.TRUE);
        stored.setUsableChecks(List.of("validated", "errors"));
        stored.setSchemaChecks(List.of("validated"));
        stored.setDataComponentTypes(List.of("ChartPro"));
        stored.setMinUsableRate(0.9);
        stored.setAllowedUnusableCases(List.of("P2-G10"));
        when(repository.findFirstByActiveTrueOrderByUpdatedAtDesc()).thenReturn(Optional.of(stored));

        Map<String, Object> policy = service.activePolicy();

        assertThat(policy.get("source")).isEqualTo("mongo");
        assertThat(policy.get("version")).isEqualTo("policy-test");
        assertThat(policy.get("usableChecks")).isEqualTo(List.of("validated", "errors"));
        assertThat(policy.get("minUsableRate")).isEqualTo(0.9);
        assertThat(policy.get("allowedUnusableCases")).isEqualTo(List.of("P2-G10"));
    }

    /** 空判据必须拒绝：否则所有结果都会被判为可用 */
    @Test
    void rejectsEmptyUsableChecks() {
        assertThatThrownBy(() -> service.save(Map.of(
                "version", "bad-policy",
                "usableChecks", List.of()), "tester", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("usableChecks");
    }

    @Test
    void rejectsMissingVersion() {
        assertThatThrownBy(() -> service.save(Map.of(
                "usableChecks", List.of("validated")), "tester", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("version");
    }

    @Test
    void savesAndActivates() {
        when(repository.findByVersion(anyString())).thenReturn(Optional.empty());
        when(repository.findByActiveTrue()).thenReturn(List.of());
        when(repository.save(any(AiEvalPolicy.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.save(Map.of(
                "version", "policy-2",
                "usableChecks", List.of("validated", "errors", "applySmoke"),
                "minUsableRate", 0.8), "tester", true);

        assertThat(result.get("version")).isEqualTo("policy-2");
        assertThat(result.get("active")).isEqualTo(true);
        assertThat(result.get("created")).isEqualTo(true);
    }

    /** 没给 schemaChecks 时退回 usableChecks，避免结构通过率算不出来 */
    @Test
    void fallsBackSchemaChecks() {
        when(repository.findByVersion(anyString())).thenReturn(Optional.empty());
        when(repository.save(any(AiEvalPolicy.class))).thenAnswer(inv -> inv.getArgument(0));

        service.save(Map.of(
                "version", "policy-3",
                "usableChecks", List.of("validated", "errors"),
                "schemaChecks", List.of()), "tester", false);

        var captor = org.mockito.ArgumentCaptor.forClass(AiEvalPolicy.class);
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        assertThat(captor.getValue().getSchemaChecks()).isNotEmpty();
        assertThat(captor.getValue().getDataComponentTypes()).isNotEmpty();
    }
}

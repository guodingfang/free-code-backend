package com.free.eval.support;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code expect} 键白名单：让"写错键名"变成当场报错，而不是静默失效。
 * <p>
 * 为什么值得单独测：{@code ExpectAssertions.translate} 认不出的键会直接忽略，
 * 于是「AI 把 requiredTypes 写成 requiredTpyes」那条断言永不执行，
 * 而看板一切正常 —— 这是整个评测链路里最难发现的一类失败。
 */
class ExpectKeysTest {

    @Test
    void acceptsAllKnownKeys() {
        assertThatCode(() -> ExpectKeys.validate(ExpectKeys.all())).doesNotThrowAnyException();
    }

    @Test
    void rejectsTypoWithCandidate() {
        // requiredTpyes 是 requiredTypes 的字母位置错误（真实场景：手打/AI 生成都可能）
        assertThatThrownBy(() -> ExpectKeys.validate(setOf("requiredTpyes")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不是合法键")
                .hasMessageContaining("requiredTypes");
    }

    @Test
    void rejectsCaseMismatchWithCandidate() {
        assertThatThrownBy(() -> ExpectKeys.validate(setOf("RequiredTypes")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requiredTypes");
    }

    @Test
    void rejectsDeadKeysWithReason() {
        // 死键要给"为什么不能用"，否则下一个人还会加回来
        assertThatThrownBy(() -> ExpectKeys.validate(setOf("mustApply")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已废弃")
                .hasMessageContaining("applySmoke");
    }

    @Test
    void deadKeyRequiresNoBackingImplementation() {
        assertThatThrownBy(() -> ExpectKeys.validate(setOf("requiredMetrics")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无 backing 实现");
    }

    @Test
    void noCandidateWhenFarFromAny() {
        // 完全不像拼写错误时不要硬给候选，否则误导
        assertThat(ExpectKeys.closest("completelyDifferentThing")).isNull();
    }

    @Test
    void usabilityKeysAreMarked() {
        // 这两个是唯一能改变"页面是否可用"结论的键，分级不能错
        assertThat(ExpectKeys.effectOf("maxErrors")).isEqualTo(ExpectKeys.EFFECT_USABILITY);
        assertThat(ExpectKeys.effectOf("forbidInventedApis")).isEqualTo(ExpectKeys.EFFECT_USABILITY);
        // 观察项示例：不影响可用率
        assertThat(ExpectKeys.effectOf("requiredTypes")).isEqualTo(ExpectKeys.EFFECT_OBSERVATION);
    }

    @Test
    void emptyOrNullKeysPass() {
        assertThatCode(() -> ExpectKeys.validate(null)).doesNotThrowAnyException();
        assertThatCode(() -> ExpectKeys.validate(Set.of())).doesNotThrowAnyException();
    }

    private static Set<String> setOf(String... keys) {
        return new LinkedHashSet<>(java.util.List.of(keys));
    }
}

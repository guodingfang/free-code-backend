package com.free.page.util;

import com.free.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 页面版本号语义化规则：历史整数平移、补丁位自增、显式传入校验、旧整数兼容。
 */
class PageVersionSupportTest {

    @Test
    void normalizeMigratesLegacyIntegerToPatchSlot() {
        assertThat(PageVersionSupport.normalize("14")).isEqualTo("1.0.14");
        assertThat(PageVersionSupport.normalize("1.0.14")).isEqualTo("1.0.14");
        assertThat(PageVersionSupport.normalize("1.10.0")).isEqualTo("1.10.0");
        assertThat(PageVersionSupport.normalize(null)).isEqualTo("1.0.0");
        assertThat(PageVersionSupport.normalize("")).isEqualTo("1.0.0");
    }

    @Test
    void bumpPatchOnlyIncrementsPatchSlot() {
        assertThat(PageVersionSupport.bumpPatch("1.0.14")).isEqualTo("1.0.15");
        assertThat(PageVersionSupport.bumpPatch("1.0.9")).isEqualTo("1.0.10");
        // 历史整数先平移，再加一
        assertThat(PageVersionSupport.bumpPatch("14")).isEqualTo("1.0.15");
        // 主/次版本不自动升
        assertThat(PageVersionSupport.bumpPatch("1.9.0")).isEqualTo("1.9.1");
        // 空值与 0 都从 1.0.0 开始
        assertThat(PageVersionSupport.bumpPatch(null)).isEqualTo("1.0.1");
        assertThat(PageVersionSupport.bumpPatch("0")).isEqualTo("1.0.1");
    }

    @Test
    void explicitPublishVersionMustBeSemver() {
        assertThat(PageVersionSupport.requireExplicit("1.10.0")).isEqualTo("1.10.0");
        assertThat(PageVersionSupport.requireExplicit("2.0.0")).isEqualTo("2.0.0");
        assertThatThrownBy(() -> PageVersionSupport.requireExplicit("14"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PageVersionSupport.requireExplicit("v1.0.0"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PageVersionSupport.requireExplicit("1.0"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PageVersionSupport.requireExplicit(null))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void deployAndRollbackAcceptSemverAndLegacyInteger() {
        assertThat(PageVersionSupport.requireLookup("1.0.14")).isEqualTo("1.0.14");
        assertThat(PageVersionSupport.requireLookup("14")).isEqualTo("1.0.14");
        assertThatThrownBy(() -> PageVersionSupport.requireLookup("1.0"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PageVersionSupport.requireLookup("abc"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void versionLengthIsBoundedForStorage() {
        String tooLong = "1.0." + "9".repeat(18);
        assertThat(tooLong.length()).isGreaterThan(20);
        assertThatThrownBy(() -> PageVersionSupport.requireExplicit(tooLong))
                .isInstanceOf(BusinessException.class);
    }
}

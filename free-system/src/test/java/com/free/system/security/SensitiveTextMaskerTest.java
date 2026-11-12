package com.free.system.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SensitiveTextMaskerTest {

    @Test
    void masksCommonSecretKeys() {
        String text = "token=abc123, secret: xyz, password='p@ss', authorization: Bearer zzz, count=1";
        String masked = SensitiveTextMasker.mask(text);

        assertThat(masked).doesNotContain("abc123", "xyz", "p@ss", "Bearer zzz");
        assertThat(masked).contains("token=***", "secret=***", "password=***", "authorization=***");
        assertThat(masked).contains("count=1");
    }

    @Test
    void keepsPlainText() {
        assertThat(SensitiveTextMasker.mask("发布页面 v3")).isEqualTo("发布页面 v3");
    }
}

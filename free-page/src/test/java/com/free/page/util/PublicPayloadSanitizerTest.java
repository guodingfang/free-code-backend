package com.free.page.util;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PublicPayloadSanitizerTest {

    private static Map<String, Object> headers() {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("apiId", "{{ localStorage.getItem('appId') }}");
        headers.put("tenantId", "{{ localStorage.getItem('tenantId') }}");
        return headers;
    }

    @Test
    void removesHardcodedTokenHeader() {
        Map<String, Object> headers = headers();
        headers.put("token", "eyJhbGciOiJIUzI1NiJ9.real.credential");

        Map<String, Object> sanitized = PublicPayloadSanitizer.sanitizeMap(headers);

        assertThat(sanitized).containsOnlyKeys("apiId", "tenantId");
    }

    @Test
    void keepsTemplateTokenHeader() {
        Map<String, Object> headers = headers();
        headers.put("token", "{{ localStorage.getItem('token') }}");

        Map<String, Object> sanitized = PublicPayloadSanitizer.sanitizeMap(headers);

        assertThat(sanitized).containsOnlyKeys("apiId", "tenantId", "token");
        assertThat(sanitized.get("token")).isEqualTo("{{ localStorage.getItem('token') }}");
    }

    @Test
    void keepsTemplateInsidePrefixedCredential() {
        Map<String, Object> headers = headers();
        headers.put("Authorization", "Bearer {{ localStorage.getItem('token') }}");

        Map<String, Object> sanitized = PublicPayloadSanitizer.sanitizeMap(headers);

        assertThat(sanitized).containsKey("Authorization");
    }

    @Test
    void removesPrefixedHardcodedCredential() {
        Map<String, Object> headers = headers();
        headers.put("Authorization", "Bearer eyJhbGciOiJIUzI1NiJ9.real.credential");

        Map<String, Object> sanitized = PublicPayloadSanitizer.sanitizeMap(headers);

        assertThat(sanitized).doesNotContainKey("Authorization");
    }

    @Test
    void matchesSensitiveKeysCaseInsensitively() {
        Map<String, Object> headers = headers();
        headers.put("X-Access-Token", "{{ localStorage.getItem('token') }}");
        headers.put("API-KEY", "literal-key");

        Map<String, Object> sanitized = PublicPayloadSanitizer.sanitizeMap(headers);

        assertThat(sanitized).containsKey("X-Access-Token");
        assertThat(sanitized).doesNotContainKey("API-KEY");
    }

    @Test
    void treatsNonStringSensitiveValueAsLiteral() {
        Map<String, Object> headers = headers();
        headers.put("token", 12345);
        headers.put("secret", null);

        Map<String, Object> sanitized = PublicPayloadSanitizer.sanitizeMap(headers);

        assertThat(sanitized).containsOnlyKeys("apiId", "tenantId");
    }

    @Test
    void sanitizesNestedEnvsHeaders() {
        Map<String, Object> envHeaders = headers();
        envHeaders.put("token", "{{ localStorage.getItem('token') }}");
        envHeaders.put("cookie", "SESSION=abc123");

        Map<String, Object> env = Map.of("baseUrl", "http://example.test/api", "headers", envHeaders);
        Map<String, Object> envs = new LinkedHashMap<>();
        envs.put("test", env);

        Map<String, Object> sanitized = PublicPayloadSanitizer.sanitizeMap(envs);

        @SuppressWarnings("unchecked")
        Map<String, Object> sanitizedEnv = (Map<String, Object>) sanitized.get("test");
        @SuppressWarnings("unchecked")
        Map<String, Object> sanitizedHeaders = (Map<String, Object>) sanitizedEnv.get("headers");
        assertThat(sanitizedHeaders).containsKey("token");
        assertThat(sanitizedHeaders).doesNotContainKey("cookie");
        assertThat(sanitizedHeaders).containsKeys("apiId", "tenantId");
    }

    @Test
    void sanitizesInterceptorLists() {
        Map<String, Object> entry = headers();
        entry.put("value", "{{ localStorage.getItem('token') }}");
        entry.put("token", "literal");
        List<Object> interceptors = new ArrayList<>(List.of(entry));

        Object sanitized = PublicPayloadSanitizer.sanitize(interceptors);

        assertThat(sanitized).isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> sanitizedEntry = (Map<String, Object>) ((List<?>) sanitized).get(0);
        assertThat(sanitizedEntry).containsKeys("value", "apiId", "tenantId");
        assertThat(sanitizedEntry).doesNotContainKey("token");
    }

    @Test
    void doesNotMutateSource() {
        Map<String, Object> headers = headers();
        headers.put("token", "{{ localStorage.getItem('token') }}");

        PublicPayloadSanitizer.sanitizeMap(headers);

        assertThat(headers).containsKey("token");
    }

    @Test
    void keepsLiteralCredentialWhenRedactionDisabled() {
        Map<String, Object> headers = headers();
        headers.put("token", "eyJhbGciOiJIUzI1NiJ9.real.credential");
        headers.put("Authorization", "Bearer real");
        headers.put("cookie", "SESSION=abc");

        Map<String, Object> sanitized = PublicPayloadSanitizer.sanitizeMap(headers, false);

        assertThat(sanitized).containsOnlyKeys("apiId", "tenantId", "token", "Authorization", "cookie");
        assertThat(sanitized.get("token")).isEqualTo("eyJhbGciOiJIUzI1NiJ9.real.credential");
    }

    @Test
    void stillCopiesWhenRedactionDisabled() {
        Map<String, Object> headers = headers();
        headers.put("token", "literal");

        Map<String, Object> sanitized = PublicPayloadSanitizer.sanitizeMap(headers, false);

        assertThat(sanitized).isNotSameAs(headers);
        assertThat(sanitized).containsEntry("token", "literal");
        assertThat(headers).containsEntry("token", "literal");
    }

    @Test
    void sanitizeWithFlagAppliesToNestedStructures() {
        Map<String, Object> envHeaders = headers();
        envHeaders.put("token", "literal-token");
        List<Object> interceptors = new ArrayList<>(List.of(envHeaders));

        Object redacted = PublicPayloadSanitizer.sanitize(interceptors, true);
        Object kept = PublicPayloadSanitizer.sanitize(interceptors, false);

        assertThat(asFirstMap(redacted)).doesNotContainKey("token");
        assertThat(asFirstMap(kept)).containsEntry("token", "literal-token");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asFirstMap(Object list) {
        return (Map<String, Object>) ((List<?>) list).get(0);
    }
}

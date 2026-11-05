package com.free.knowledge.config;

import com.free.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InternalTokenInterceptorTest {

    @Test
    void rejectsEverythingWhenTokenNotConfigured() {
        InternalTokenInterceptor interceptor = new InternalTokenInterceptor(properties(""));
        MockHttpServletRequest request = new MockHttpServletRequest();

        assertThatThrownBy(() -> interceptor.preHandle(request, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("内部接口未启用");
    }

    @Test
    void rejectsMissingOrWrongToken() {
        InternalTokenInterceptor interceptor = new InternalTokenInterceptor(properties("s3cret"));

        MockHttpServletRequest missing = new MockHttpServletRequest();
        assertThatThrownBy(() -> interceptor.preHandle(missing, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class);

        MockHttpServletRequest wrong = new MockHttpServletRequest();
        wrong.addHeader(InternalTokenInterceptor.HEADER, "other");
        assertThatThrownBy(() -> interceptor.preHandle(wrong, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void acceptsMatchingToken() {
        InternalTokenInterceptor interceptor = new InternalTokenInterceptor(properties("s3cret"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(InternalTokenInterceptor.HEADER, "s3cret");

        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
    }

    private KnowledgeProperties properties(String token) {
        KnowledgeProperties properties = new KnowledgeProperties();
        properties.getInternal().setToken(token);
        return properties;
    }
}

package com.free.system.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * free-system 的 MVC 扩展点。
 * <p>
 * free-common 的 {@code WebMvcConfig} 负责 /api/** 的用户上下文，这里是本服务额外的拦截器；
 * 多个 {@link WebMvcConfigurer} 会被合并执行，互不覆盖。
 */
@Configuration
@RequiredArgsConstructor
public class SystemWebMvcConfig implements WebMvcConfigurer {

    private final InternalTokenInterceptor internalTokenInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(internalTokenInterceptor)
                .addPathPatterns("/internal/**");
    }
}

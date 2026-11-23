package com.free.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 启动自检：把「还在用开发期妥协配置」这件事**喊出来**，而不是等出问题再翻文档。
 * <p>
 * 为什么要做：这个仓库刻意保留了几个开发期默认值（上游密钥、JWT secret、CORS 通配），
 * 理由是本地反复重启时环境变量经常丢，排查成本高于风险。代价是 —— 如果直接把这套配置搬上生产，
 * 没有任何提示，只有等密钥泄露或被人伪造身份才发现。CLAUDE.md 里写了要求，
 * 但**文档不会在启动时说话**，日志会。
 * <p>
 * 判定方式：看环境变量在不在，而不是把密钥明文抄进代码来比对 ——
 * 那样等于给同一个密钥多加一份拷贝，反而扩大泄露面。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StartupConfigCheck {

    private final AiProperties properties;
    private final Environment environment;

    @EventListener(ApplicationReadyEvent.class)
    public void check() {
        String apiKey = properties.getProvider() == null ? null : properties.getProvider().getApiKey();
        boolean fromEnv = StringUtils.hasText(System.getenv("AI_API_KEY"))
                || StringUtils.hasText(System.getenv("DEEPSEEK_API_KEY"));
        boolean prodProfile = String.join(",", environment.getActiveProfiles()).contains("prod");

        if (StringUtils.hasText(apiKey) && !fromEnv) {
            log.warn("⚠️ 上游密钥不是从环境变量来的，用的是配置文件里的开发默认值"
                    + "（该值已进入 git 历史）。上生产前必须：① 到上游网关轮换；"
                    + "② 把 application.yml 与 docs/nacos/free-ai.yml 的 api-key 改成 ${AI_API_KEY:}；"
                    + "③ 在 Nacos 配正式密钥。当前 AI 功能可用，但这个密钥不该出现在生产。");
            if (prodProfile) {
                // prod 下还用开发密钥是明确的配置错误，值得用 error 级别单独喊一次
                log.error("❌ prod profile 仍在使用开发默认上游密钥，请立即改为环境变量或 Nacos 注入");
            }
        }
    }
}

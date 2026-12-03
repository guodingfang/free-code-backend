package com.free.eval.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 启动自检：把「删题不会解绑候选」这件事在启动时喊出来。
 * <p>
 * <b>为什么必须自检，而不是等删题时才 warn</b>：
 * {@code knowledge.internal.token} 缺失时，删题后的解绑回调会静默失效 ——
 * 候选停在 {@code accepted} 并挂着已失效的 caseId，那个页面就**永久锁死**，
 * 再「登记为考题」会被「已是一道题」挡住，而题库里其实已经没有那道题。
 * <p>
 * 人看到的现象是「删了题还是登记不上」，与 token 配置毫无关联，
 * 排查要从「页面登记」一路走到「删题回调」才能找到——这条链太长，
 * 等出了问题再提示等于没提示。启动时喊一次，成本是一个日志行。
 * <p>
 * 判定方式：看环境变量与配置文件是否都为空，不比对明文值。
 */
@Slf4j
@Component
public class StartupConfigCheck {

    private final Environment environment;

    /**
     * 与 {@code CandidateUnlinkClient} 用的是同一个键。
     * <p>
     * 刻意允许从 {@code knowledge.internal.token} 回退：free-eval 与
     * free-knowledge / free-ai 共享同一把内部凭证，同一个部署里没必要配两份，
     * 而配两份必然出现「一处改了另一处没改」的漂移。
     */
    @Value("${knowledge.internal.token:}")
    private String internalToken;

    public StartupConfigCheck(Environment environment) {
        this.environment = environment;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void check() {
        if (StringUtils.hasText(internalToken)) {
            return;
        }
        log.warn("⚠️ knowledge.internal.token 未配置：删题后**不会**通知 free-ai 解绑候选。"
                + "后果：删了题，对应候选仍停在 accepted 且挂着已失效 caseId，"
                + "那个页面永久锁死 —— 再「登记为考题」会被「已是一道题」挡住，"
                + "而题库里其实已经没有那道题。"
                + "表现是「删了题还是登记不上」，与 token 毫无关联，极难排查。"
                + "修法：给 free-eval 配 KNOWLEDGE_INTERNAL_TOKEN（与 free-ai / free-knowledge 同一把）。"
                + "临时兜底：调 POST /api/ai/eval/candidates/{id}/reset 人工解除。");
        if (String.join(",", environment.getActiveProfiles()).contains("prod")) {
            // 生产环境缺这把 token 是明确配置错误，用 error 单独喊一次
            log.error("❌ prod profile 下 knowledge.internal.token 仍为空："
                    + "删题解绑功能等于关闭，请立即在 Nacos 或环境变量注入");
        }
    }
}

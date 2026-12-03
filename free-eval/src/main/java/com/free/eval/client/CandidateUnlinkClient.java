package com.free.eval.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 通知 free-ai「这道题被删了」。
 * <p>
 * <b>为什么必须有这一步</b>：题库与候选题分属两个服务、两张表。
 * 删题只动 {@code ai_eval_cases}，而候选仍是 {@code accepted} 且挂着已失效的 caseId。
 * 于是那个页面被**永久锁住**：人想重新登记会被「已是一个题」挡住，
 * 而题库里其实已经没有那道题了。
 * <p>
 * 这类"跨服务一致性"如果靠查询时校验（每次登记都去题库问 caseId 还在不在），
 * 会把一个纯本地判断变成一次远程调用，登记路径变慢且更容易失败。
 * 用事件回调则只在"删题"这个低频动作上付一次成本。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CandidateUnlinkClient {

    private static final String PATH = "/internal/quality/samples/case-deleted";

    @Qualifier("evalAiWebClient")
    private final WebClient evalAiWebClient;

    @Value("${knowledge.internal.token:}")
    private String internalToken;

    /**
     * 解除候选与已删题目的绑定。
     * <p>
     * 失败只记 warn：题目已经删掉了，候选这边残留一条 accepted 是**可修的状态**
     * （重新登记会被挡，但人工改库或下次删题会清掉）；
     * 而删题本身不能因为回调失败而回滚 —— 那是用户明确要做的动作。
     */
    public void unlink(String caseId) {
        if (caseId == null || caseId.isBlank()) {
            return;
        }
        if (internalToken == null || internalToken.isBlank()) {
            // ⚠️ 必须是 warn 而不是 debug：token 没配意味着解绑**永远不会生效**，
            // 于是每次删题都会留下一个被锁死的页面（候选仍 accepted、挂着失效 caseId），
            // 而人想重新登记会被「已是一道题」挡住。用 debug 的话这个故障完全不可见，
            // 只能靠用户报「删了题还是登记不上」才发现。
            log.warn("未配置 knowledge.internal.token，删题后无法解绑候选 caseId={} —— "
                    + "该页面会锁死（重新登记被拒）。请在 free-eval 的环境里配置该 token", caseId);
            return;
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("caseId", caseId);
            String response = evalAiWebClient.post()
                    .uri(PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Internal-Token", internalToken)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(5));
            log.info("候选解绑通知已发出 caseId={} resp={}", caseId,
                    response == null ? "-" : response.substring(0, Math.min(120, response.length())));
        } catch (RuntimeException e) {
            log.warn("候选解绑通知失败 caseId={}: {}（题目已删，候选状态需人工确认）"
                    + " —— 可在页面上调 POST /api/ai/eval/candidates/{id}/reset 自救",
                    caseId, e.getMessage());
        }
    }
}

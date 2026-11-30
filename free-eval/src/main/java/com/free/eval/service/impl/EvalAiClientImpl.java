package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.eval.service.EvalAiClient;
import com.free.eval.support.EvalJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 调 free-ai 的生成接口（SSE），把终态收出来。
 * <p>
 * 只关心 {@code done} / {@code error} 两种事件：
 * {@code delta} 是给前端做打字机效果的，评测不需要，收了反而白占内存
 * （一份 PageSchema 可能几十万字）。
 * <p>
 * ⚠️ 超时必须显式给：页面场景要回吐整份 PageSchema，{@code P2-G11}（page_modify）
 * 实测单条约 182 秒。默认的几秒读超时会把正常的长任务截断成"空响应"，
 * 而空响应又会被判定成生成失败 —— 那是**测量错误**，不是生成质量问题。
 */
@Slf4j
@Service
public class EvalAiClientImpl implements EvalAiClient {

    private final WebClient webClient;
    private final EvalJson evalJson;
    private final Duration generateTimeout;
    private final String username;
    private final String userId;

    public EvalAiClientImpl(
            @Qualifier("evalAiWebClient") WebClient webClient,
            EvalJson evalJson,
            @Value("${eval.ai.generate-timeout:300s}") Duration generateTimeout,
            @Value("${eval.ai.username:admin}") String username,
            @Value("${eval.ai.user-id:1}") String userId) {
        this.webClient = webClient;
        this.evalJson = evalJson;
        this.generateTimeout = generateTimeout;
        this.username = username;
        this.userId = userId;
    }

    @Override
    public Map<String, Object> generate(Map<String, Object> request, String evalRunId) {
        return generate(request, evalRunId, null);
    }

    @Override
    public Map<String, Object> generate(Map<String, Object> request, String evalRunId,
                                        String lessonMode) {
        long started = System.currentTimeMillis();
        AtomicReference<JsonNode> done = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();

        try {
            Flux<ServerSentEvent<String>> events = webClient.post()
                    .uri("/api/ai/chat/stream")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    // 内部调用用 X-* 头传身份（与网关注入下游的方式一致）
                    .header("X-User-Id", userId)
                    .header("X-Username", username)
                    // 让 free-ai 把埋点标成 source=eval：评测流量不能淹掉线上指标
                    .header("X-Eval-Run-Id", evalRunId == null ? "" : evalRunId)
                    // 规则注入开关：两臂对照的唯一差别就在这个头
                    .header("X-Lessons", lessonMode == null || lessonMode.isBlank()
                            ? "auto" : lessonMode)
                    .bodyValue(request)
                    .retrieve()
                    .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                    });

            events.takeUntil(event -> isTerminal(event.event()))
                    .doOnNext(event -> {
                        if (isTerminal(event.event())) {
                            JsonNode payload = evalJson.tryRead(event.data());
                            if ("done".equals(event.event()) || "run.completed".equals(event.event())) {
                                done.set(payload);
                            } else {
                                error.set(describeError(payload, event.data()));
                            }
                        }
                    })
                    .blockLast(generateTimeout.plusSeconds(30));
        } catch (RuntimeException e) {
            // 超时 / 连接断开 / 网关错误页：都当"这次生成失败"，但不抛出去打断整轮评测
            if (error.get() == null) {
                error.set(e.getClass().getSimpleName() + ": " + safeMessage(e));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("done", done.get());
        result.put("error", error.get() == null ? null
                : Map.of("code", -1, "message", error.get()));
        result.put("totalMs", System.currentTimeMillis() - started);
        return result;
    }

    private static boolean isTerminal(String event) {
        return "done".equals(event) || "run.completed".equals(event)
                || "error".equals(event) || "run.failed".equals(event);
    }

    /**
     * 错误信息要带上下文：额度用尽 / 网关超时 / 空 body 的现象长得很像，
     * 只留一句 "-1: " 事后完全无法定位（实测踩过：当日 AI 额度用完，11 条全报失败却没有原因）。
     */
    private String describeError(JsonNode payload, String raw) {
        if (payload != null) {
            String message = payload.path("message").asText("");
            int code = payload.path("code").asInt(-1);
            if (!message.isBlank()) {
                return code + ": " + message;
            }
            return payload.toString();
        }
        return raw == null || raw.isBlank() ? "空响应体" : raw.substring(0, Math.min(300, raw.length()));
    }

    private static String safeMessage(Throwable e) {
        String message = e.getMessage();
        return message == null ? e.getClass().getSimpleName() : message;
    }
}

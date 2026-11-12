package com.free.ai.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * P2 评测告警：gate 失败 / breaking / 通过率下降时发飞书或通用 Webhook。
 * <p>
 * 告警不是生成主链路的一部分；未配置 webhook 时只返回 not_configured，不影响任何接口。
 */
@Slf4j
@Service
public class EvalAlertService {

    private static final long DEDUP_MILLIS = 10 * 60 * 1000L;

    private final EvalDriftService evalDriftService;
    private final RestTemplate restTemplate;
    private final boolean enabled;
    private final String type;
    private final String webhook;
    private final String secret;
    private final double minSchemaRate;
    private final Map<String, Long> sent = new ConcurrentHashMap<>();

    public EvalAlertService(EvalDriftService evalDriftService,
                            @Value("${ai.eval.alert.enabled:false}") boolean enabled,
                            @Value("${ai.eval.alert.type:generic}") String type,
                            @Value("${ai.eval.alert.webhook:}") String webhook,
                            @Value("${ai.eval.alert.secret:}") String secret,
                            @Value("${ai.eval.alert.min-schema-rate:0.9}") double minSchemaRate) {
        this.evalDriftService = evalDriftService;
        this.enabled = enabled;
        this.type = StringUtils.hasText(type) ? type.trim().toLowerCase() : "generic";
        this.webhook = webhook == null ? "" : webhook.trim();
        this.secret = secret == null ? "" : secret.trim();
        this.minSchemaRate = minSchemaRate;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        this.restTemplate = new RestTemplate(factory);
    }

    public Map<String, Object> config() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", enabled);
        result.put("configured", StringUtils.hasText(webhook));
        result.put("type", type);
        result.put("minSchemaRate", minSchemaRate);
        return result;
    }

    public Map<String, Object> test() {
        if (!enabled || !StringUtils.hasText(webhook)) {
            return result(false, "not_configured", null);
        }
        boolean ok = send("【测试】P2 生成质量告警通道已连通");
        return result(ok, ok ? "sent" : "send_failed", "test");
    }

    public Map<String, Object> notifyRun(String runId) {
        Map<String, Object> run = StringUtils.hasText(runId)
                ? evalDriftService.run(runId)
                : evalDriftService.latest();
        if (run == null) {
            return result(false, "run_not_found", runId);
        }
        String id = String.valueOf(run.get("runId"));
        boolean gatePassed = Boolean.TRUE.equals(run.get("gatePassed"));
        int breaking = number(run.get("breaking"));
        double schemaRate = decimal(run.get("schemaRate"));
        double applyRate = decimal(run.get("applyRate"));
        boolean unhealthy = !gatePassed || breaking > 0 || schemaRate < minSchemaRate || applyRate < 1.0;
        if (!unhealthy) {
            return result(false, "healthy", id);
        }
        if (!enabled || !StringUtils.hasText(webhook)) {
            return result(false, "not_configured", id);
        }
        long now = System.currentTimeMillis();
        Long last = sent.get(id);
        if (last != null && now - last < DEDUP_MILLIS) {
            return result(false, "deduplicated", id);
        }
        String text = "【P2 生成质量告警】\n"
                + "run: " + id + "\n"
                + "Schema: " + run.get("schemaPassed") + "/" + run.get("schemaTotal")
                + " (" + percent(schemaRate) + ")\n"
                + "Apply: " + run.get("applyPassed") + "/" + run.get("applyTotal")
                + " (" + percent(applyRate) + ")\n"
                + "gate: " + gatePassed + ", stable: " + run.get("stable")
                + ", breaking: " + breaking + ", warningCases: " + run.get("warningCases");
        boolean ok = send(text);
        if (ok) {
            sent.put(id, now);
            cleanup(now);
        }
        return result(ok, ok ? "sent" : "send_failed", id);
    }

    private boolean send(String text) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            String target = webhook;
            Object body;
            if ("feishu".equals(type)) {
                body = Map.of("msg_type", "text", "content", Map.of("text", text));
            } else if ("dingtalk".equals(type)) {
                body = Map.of("msgtype", "text", "text", Map.of("content", text));
                if (StringUtils.hasText(secret)) {
                    target = dingTalkSignedUrl(webhook, secret);
                }
            } else {
                body = Map.of("text", text);
            }
            String response = restTemplate.postForObject(target,
                    new HttpEntity<>(body, headers), String.class);
            if ("dingtalk".equals(type) && StringUtils.hasText(response)
                    && !response.contains("\"errcode\":0")) {
                log.warn("钉钉告警返回失败: {}", response);
                return false;
            }
            if ("feishu".equals(type) && StringUtils.hasText(response)
                    && !response.contains("\"code\":0")) {
                log.warn("飞书告警返回失败: {}", response);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("P2 评测告警发送失败: type={}, error={}", type, e.getMessage());
            return false;
        }
    }

    /**
     * 钉钉自定义机器人加签：timestamp + "\n" + secret，HmacSHA256 后 Base64。
     */
    static String dingTalkSignedUrl(String webhook, String secret) throws Exception {
        long timestamp = System.currentTimeMillis();
        String stringToSign = timestamp + "\n" + secret;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sign = Base64.getEncoder().encodeToString(
                mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
        String encoded = URLEncoder.encode(sign, StandardCharsets.UTF_8);
        return webhook + (webhook.contains("?") ? "&" : "?")
                + "timestamp=" + timestamp + "&sign=" + encoded;
    }

    private Map<String, Object> result(boolean sentOk, String reason, String runId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sent", sentOk);
        result.put("reason", reason);
        result.put("runId", runId);
        result.put("enabled", enabled);
        result.put("configured", StringUtils.hasText(webhook));
        return result;
    }

    private int number(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private double decimal(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    private String percent(double value) {
        return Math.round(value * 1000) / 10.0 + "%";
    }

    private void cleanup(long now) {
        if (sent.size() > 200) {
            sent.entrySet().removeIf(entry -> now - entry.getValue() > DEDUP_MILLIS);
        }
    }
}

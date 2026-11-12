package com.free.ai.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 评测告警：通用 / 飞书 / 钉钉 Webhook。
 */
public interface EvalAlertService {

    Map<String, Object> config();

    Map<String, Object> test();

    Map<String, Object> notifyRun(String runId);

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
}

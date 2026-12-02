package com.free.page.client.quality;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 页面发布回调：告诉 free-ai「这个页面人认可上线了」。
 * <p>
 * <b>为什么发布是强信号</b>：采纳上报只说明"我保存了"，发布说明"我认可它上线"。
 * 两者都收，但飞轮筛样本时优先用发布过的 —— 它们是「人真正接受的页面」。
 *
 * <h3>为什么和页面索引回调放在一起</h3>
 * 用的是同一个 {@code afterCommit} 机制、同一个 RestTemplate。
 * 发布是一个"事实已发生"的事件，两个消费方（知识域建索引、质量域记样本）平行处理，
 * 谁也不该阻塞谁 —— 所以两个回调都 fail-open。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QualitySampleClient {

    private static final String PUBLISHED_URL =
            "http://free-ai/internal/quality/samples/published";

    private final RestTemplate loadBalancedRestTemplate;

    @Value("${knowledge.internal.token:}")
    private String internalToken;

    /**
     * 通知 free-ai「该页面已发布」。
     * <p>
     * 失败只记 warn：发布本身已经成功，样本标记失败顶多是少了几个"已认可"标记，
     * 不能因此让页面发布回滚。
     */
    public void markPublished(Long pageId) {
        if (internalToken == null || internalToken.isBlank() || pageId == null) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("pageId", String.valueOf(pageId));

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("X-Internal-Token", internalToken);

            Map<?, ?> body = loadBalancedRestTemplate.exchange(PUBLISHED_URL, HttpMethod.POST,
                    new HttpEntity<>(payload, headers), Map.class).getBody();
            Object code = body == null ? null : body.get("code");
            if (!(code instanceof Number) || ((Number) code).intValue() != 0) {
                log.warn("发布样本标记失败: pageId={}, code={}", pageId, code);
            }
        } catch (Exception e) {
            log.warn("发布样本标记异常，忽略: pageId={}, error={}", pageId, e.getMessage());
        }
    }
}

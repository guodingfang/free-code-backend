package com.free.ai.client.page;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.support.AiJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

/**
 * 读页面模块的 PageSchema（用于采集「人最终保存版」）。
 * <p>
 * <b>为什么需要它</b>：采集要把「AI 初稿」和「人改完的最终版」比出差异，
 * 而最终版只存在 free-page 的 {@code page_schemas} 里。
 *
 * <h3>为什么用 {@code /api/pages/detail} 而不是知识域的页面索引</h3>
 * {@code rq_page_index} 存的是**摘要**（给检索用的骨架），不是完整 schema。
 * 算 diff 需要完整的 {@code elementsMap} / {@code apis} / {@code variables}。
 *
 * <h3>失败一律返回 null</h3>
 * 采集是旁路：页面读不到时宁可这次不采集，也不能让保存流程失败。
 */
@Slf4j
@Component
public class PageSchemaClient {

    /**
     * Nacos 服务名。
     * <p>
     * 写死而非配置化：这是同一个仓库里的固定服务，名字不会变；
     * 而"配置项缺了就去猜"比写死更危险 —— 猜错会静默采不到样本，看起来像"没人用"。
     */
    private static final String SERVICE_ID = "free-page";
    private static final String DETAIL_PATH = "/api/pages/detail?id=";

    private final RestTemplate pageResourceRestTemplate;
    private final AiJson aiJson;

    public PageSchemaClient(@Qualifier("pageResourceRestTemplate") RestTemplate pageResourceRestTemplate,
                            AiJson aiJson) {
        this.pageResourceRestTemplate = pageResourceRestTemplate;
        this.aiJson = aiJson;
    }

    /**
     * 取一份完整 PageSchema。
     *
     * @return 解析成功返回对象节点；页面不存在 / 服务不可用 / 返回体异常时返回 {@code null}
     */
    public JsonNode fetch(String pageId) {
        if (!StringUtils.hasText(pageId)) {
            return null;
        }
        try {
            String response = pageResourceRestTemplate.getForObject(
                    "http://" + SERVICE_ID + DETAIL_PATH + pageId, String.class);
            if (!StringUtils.hasText(response)) {
                return null;
            }
            JsonNode root = aiJson.tryRead(response);
            if (root == null || root.path("code").asInt(-1) != 0) {
                log.debug("读取页面 schema 失败 pageId={} code={}", pageId,
                        root == null ? "-" : root.path("code").asInt(-1));
                return null;
            }
            JsonNode data = root.path("data");
            // 页面服务返回的是直接一个 schema 对象（不是 {schema: ...} 包一层）
            return data.isObject() && !data.isEmpty() ? data : null;
        } catch (RuntimeException e) {
            // 旁路：失败不抛
            log.debug("读取页面 schema 异常 pageId={}: {}", pageId, e.getMessage());
            return null;
        }
    }
}

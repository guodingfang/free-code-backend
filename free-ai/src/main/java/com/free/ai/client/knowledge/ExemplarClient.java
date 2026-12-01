package com.free.ai.client.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 范例池的**读取**通道（free-ai → free-knowledge）。
 * <p>
 * <b>为什么现在才加</b>：范例池从上线起就只有写入（{@code ExemplarReporter}），
 * 从来没有读取 —— {@code /api/knowledge/exemplars/search} 全仓零调用、
 * {@code markHit} 零调用。池子只进不出，{@code exemplarUplift} 也就永远是空。
 * 一个只写不读的通道比没有它更糟：它让看板看起来"有在积累"，实际上一分钱没花在生成上。
 * <p>
 * <b>为什么只取结构提纲，不取完整 schema</b>：一条范例是一整份 PageSchema（几万字）。
 * 直接塞 few-shot 会把一次生成的上下文吃掉一大半，而模型真正需要的信息是
 * "这类页面长什么样"（有哪些元素、大概多少个），不是逐字复刻。
 * 所以这里用 {@code elementTypes} + {@code componentCount} 拼一行提纲，
 * 成本从几万字符降到几十个字符。
 * <p>
 * 三条纪律（与 {@link KnowledgeClient} 一致）：不阻塞、不带模型密钥、失败降级为空。
 */
@Slf4j
@Component
public class ExemplarClient {

    private static final String SEARCH_PATH = "/api/knowledge/exemplars/search";
    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";

    private final RestTemplate knowledgeRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;

    public ExemplarClient(@Qualifier("knowledgeRetrieveRestTemplate") RestTemplate knowledgeRestTemplate,
                          AiJson aiJson,
                          AiProperties properties) {
        this.knowledgeRestTemplate = knowledgeRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
    }

    /**
     * 按需求检索同类范例，返回**结构提纲**（每条形如
     * {@code 营收分析页：18 个元素，PageContainer/SearchForm/DataCard/ChartPro/TablePro}）。
     *
     * @return 提纲列表；未启用 / 无命中 / 失败都返回空列表
     */
    public List<Outline> outlines(String prompt, Long moduleId, int limit) {
        AiProperties.Exemplars config = properties.getExemplars();
        if (config == null || !config.isEnabled()) {
            return List.of();
        }
        if (!StringUtils.hasText(prompt)) {
            return List.of();
        }
        AiProperties.Knowledge knowledge = properties.getKnowledge();
        String serviceId = knowledge == null || knowledge.getServiceId() == null
                ? "" : knowledge.getServiceId().trim();
        if (!serviceId.matches(SERVICE_ID_PATTERN)) {
            return List.of();
        }
        if (knowledge.getInternalToken() == null || knowledge.getInternalToken().isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, config.getMax()));
        String url = "http://" + serviceId + SEARCH_PATH
                + "?prompt=" + URLEncoder.encode(clip(prompt, 300), StandardCharsets.UTF_8)
                + (moduleId == null ? "" : "&moduleId=" + moduleId)
                + "&limit=" + safeLimit;
        try {
            org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
            headers.set("X-Internal-Token", knowledge.getInternalToken());
            String raw = knowledgeRestTemplate.exchange(url,
                    org.springframework.http.HttpMethod.GET,
                    new org.springframework.http.HttpEntity<>(headers), String.class).getBody();
            return parse(raw, config.getMax());
        } catch (RuntimeException e) {
            // 范例是增强：知识域不可用时按"没有范例"继续，绝不阻塞生成
            log.debug("范例检索失败，本次不带范例: {}", e.getMessage());
            return List.of();
        }
    }

    private List<Outline> parse(String raw, int max) {
        if (!StringUtils.hasText(raw)) {
            return List.of();
        }
        JsonNode root = aiJson.tryRead(raw);
        if (root == null || root.path("code").asInt(-1) != 0) {
            return List.of();
        }
        JsonNode list = root.path("data");
        if (!list.isArray()) {
            return List.of();
        }
        List<Outline> outlines = new ArrayList<>();
        for (JsonNode item : list) {
            String outline = outlineOf(item);
            if (outline != null) {
                outlines.add(new Outline(item.path("id").asText(null), outline));
            }
            if (outlines.size() >= max) {
                break;
            }
        }
        return outlines;
    }

    /**
     * 一条范例的结构提纲。
     * <p>
     * 不给需求原文（{@code prompt}）：那是另一个页面的用户需求，混进当前上下文
     * 会让模型把两个需求揉在一起。只给"结构和规模"。
     */
    private String outlineOf(JsonNode item) {
        JsonNode types = item.path("elementTypes");
        int count = item.path("componentCount").asInt(0);
        if (!types.isArray() || types.isEmpty()) {
            return null;
        }
        List<String> picked = new ArrayList<>();
        for (JsonNode type : types) {
            String value = type.asText("");
            if (!value.isBlank() && !picked.contains(value)) {
                picked.add(value);
            }
            if (picked.size() >= 6) {
                break;
            }
        }
        if (picked.isEmpty()) {
            return null;
        }
        return (count > 0 ? count + " 个元素：" : "") + String.join(" / ", picked);
    }

    private static String clip(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }

    /**
     * 一条范例提纲。
     *
     * @param id   范例 id；{@code markHit} 与命中统计要靠它。为空时只注入不计命中
     * @param text 结构提纲（几十个字符）
     */
    public record Outline(String id, String text) {
    }
}

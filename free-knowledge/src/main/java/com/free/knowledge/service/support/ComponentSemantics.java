package com.free.knowledge.service.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 组件语义与选用指引（{@code classpath:component-semantics.json}）。
 * <p>
 * 为什么要有这份人工文件：组件在平台侧的 description 是空的，模型能看到的只有类型名
 * （{@code TablePro} / {@code ChartPro}）。于是出现「给 TablePro 写 pageSize」
 * 「不知道分页要用单独的 Pagination」这类错 —— 实测 G11 单条就有 12 条 UNKNOWN_PROP。
 * 光有属性名不够，模型还需要知道**什么需求下该选哪个组件**，这就是 {@code useWhen}。
 * <p>
 * 放在仓库里而不是只存库：可 review、可 diff、跟着代码走版本；改完重新 sync 即生效。
 * 直接改库会在下次 sync 时被覆盖，所以以文件为准。
 */
@Slf4j
@Component
public class ComponentSemantics {

    private static final String RESOURCE = "component-semantics.json";

    private final Map<String, Entry> entries;

    public ComponentSemantics(ObjectMapper objectMapper) {
        this.entries = load(objectMapper);
    }

    /**
     * @param type 组件类型
     * @return 该类型的语义条目；没有则 null
     */
    public Entry find(String type) {
        return type == null ? null : entries.get(type);
    }

    public int size() {
        return entries.size();
    }

    private Map<String, Entry> load(ObjectMapper objectMapper) {
        Map<String, Entry> loaded = new LinkedHashMap<>();
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            JsonNode root = objectMapper.readTree(in);
            JsonNode components = root.path("components");
            components.fields().forEachRemaining(field -> {
                JsonNode node = field.getValue();
                loaded.put(field.getKey(), new Entry(
                        text(node, "semanticDesc"),
                        text(node, "useWhen")));
            });
            log.info("组件语义已加载 {} 条（{}）", loaded.size(), RESOURCE);
        } catch (Exception e) {
            // 文件缺失或格式错只降级为「没有语义」，不能因此起不来服务
            log.warn("组件语义加载失败，useWhen 将为空: {}", e.getMessage());
        }
        return loaded;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    /** 一个组件的语义条目 */
    public record Entry(String semanticDesc, String useWhen) {
    }
}

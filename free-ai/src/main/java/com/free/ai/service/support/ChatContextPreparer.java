package com.free.ai.service.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.config.AiProperties;
import com.free.ai.model.dto.ChatStreamDTO;
import com.free.ai.scene.AiSceneHandler;
import com.free.ai.semantic.ComponentCatalogEnricher;
import com.free.ai.support.AiJson;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 生成前的上下文准备：入参校验、组件目录补齐、moduleId/pageId 解析、场景兼容判断。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatContextPreparer {

    private final AiProperties properties;
    private final AiJson aiJson;
    private final ComponentCatalogProvider componentCatalogProvider;
    private final ComponentCatalogEnricher componentCatalogEnricher;

    public ContextInfo validate(ChatStreamDTO dto, AiSceneHandler scene) {
        JsonNode schema = dto.getContext().getPageSchema();
        if (scene.requiresPageSchema() && (schema == null || schema.isNull() || !schema.isObject())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "context.pageSchema 必须是 JSON 对象");
        }
        int maxInputChars = properties.getLimits().getMaxInputChars();
        if (maxInputChars > 0 && dto.getMessage().length() > maxInputChars) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "message 超过长度上限");
        }
        byte[] contextBytes = aiJson.writeBytes(dto.getContext());
        if (contextBytes.length > properties.getLimits().getMaxContextBytes()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "上下文超过 " + properties.getLimits().getMaxContextBytes() + " 字节上限");
        }
        int schemaBytes = schema != null && schema.isObject() ? aiJson.writeBytes(schema).length : 0;
        return new ContextInfo(contextBytes.length, schemaBytes);
    }

    /** 补齐组件目录，并注入真实 prop 名 / 可绑定字段；失败不影响生成 */
    public void fillComponentCatalog(ChatStreamDTO dto) {
        if (dto.getContext() == null) {
            return;
        }
        JsonNode catalog = dto.getContext().getComponentCatalog();
        if (catalog == null || catalog.isNull() || catalog.isEmpty()) {
            try {
                JsonNode fetched = componentCatalogProvider.fetchCatalog();
                if (fetched != null && !fetched.isEmpty()) {
                    dto.getContext().setComponentCatalog(fetched);
                    catalog = fetched;
                }
            } catch (RuntimeException e) {
                log.debug("组件目录补齐失败，跳过 prop 注入: {}", e.getMessage());
                return;
            }
        }
        componentCatalogEnricher.enrich(catalog);
    }

    /** 从 context.extra 或 pageSchema 上取 moduleId，用于筛选指标 / 资源目录 */
    public Long moduleId(ChatStreamDTO dto) {
        if (dto.getContext() == null) {
            return null;
        }
        Long fromExtra = parseLong(dto.getContext().getExtra().get("moduleId"));
        if (fromExtra != null) {
            return fromExtra;
        }
        JsonNode schema = dto.getContext().getPageSchema();
        return schema != null && schema.isObject() ? parseLong(schema.get("moduleId")) : null;
    }

    public String pageId(ChatStreamDTO dto) {
        if (StringUtils.hasText(dto.getPageId())) {
            return dto.getPageId().trim();
        }
        JsonNode schema = dto.getContext().getPageSchema();
        if (schema == null || !schema.isObject()) {
            return null;
        }
        JsonNode pageId = schema.get("pageId");
        if (pageId == null || pageId.isNull()) {
            return null;
        }
        return pageId.isTextual() || pageId.isNumber() ? pageId.asText() : null;
    }

    /**
     * 允许从已有页面会话继续「按规划生成」：规划接口本身不新建会话，
     * 前端通常复用同一个 page_generate 会话。
     */
    public boolean compatibleScene(String requested, String existing) {
        return "page_generate_from_plan".equals(requested)
                && ("page_plan".equals(existing) || "page_generate".equals(existing));
    }

    private Long parseLong(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        if (node.isTextual()) {
            try {
                return Long.parseLong(node.asText().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    public record ContextInfo(int contextBytes, int schemaBytes) {
    }
}

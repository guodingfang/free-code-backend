package com.free.ai.service.impl;
import com.free.ai.service.support.ResultParser;
import com.free.ai.service.support.ParsedResult;
import com.free.ai.service.PageParseRepairService;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.chat.ChatCompletion;
import com.free.ai.client.chat.ChatMessage;
import com.free.ai.client.chat.ChatProvider;
import com.free.ai.client.chat.ChatRequest;
import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 模型输出不是合法 JSON 时的补偿：
 * 1) 先把原始输出 + 解析错误回喂模型，只修 JSON；
 * 2) 修不出来时，用原始对话消息重新生成一次，只接受合法 JSON。
 * <p>
 * 失败返回 null，主链路继续返回原文，不阻塞 SSE。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PageParseRepairServiceImpl implements PageParseRepairService {

    private static final String SCENE = "page_repair";
    private static final int MAX_RAW_CHARS = 80_000;

    private static final String REPAIR_SYSTEM_PROMPT = """
            你是一个 JSON 修复器。用户会给你一段模型原始输出和它的解析错误。
            你的任务只有一个：把这段输出修复成**完整、合法的 JSON**，不要重新设计页面。

            规则：
            1. 只输出 JSON，不要 Markdown 代码围栏，不要解释。
            2. 保留原有页面内容（apis / variables / elements / elementsMap / dicts / events）；
               不要新增或删除元素、接口、字段。
            3. 如果原文外层是 {"type":"full","schema":...}，保持这个信封；否则输出完整 PageSchema。
            4. 原文缺少闭合括号时补齐；原文夹带说明文字时删除说明文字。
            5. 无法恢复时输出 {"type":"raw","error":"无法修复"}，不要编造页面。
            """;

    private final AiProperties properties;
    private final ChatProvider chatProvider;
    private final ResultParser resultParser;
    private final AiJson aiJson;

    public RepairOutcome repair(String rawContent, List<String> parseWarnings) {
        return repair(rawContent, parseWarnings, null);
    }

    public RepairOutcome repair(String rawContent, List<String> parseWarnings,
                                List<ChatMessage> originalMessages) {
        if (!StringUtils.hasText(rawContent) || rawContent.length() > MAX_RAW_CHARS) {
            return regenerate(originalMessages);
        }
        RepairOutcome repaired = tryRepair(rawContent, parseWarnings);
        if (repaired != null) {
            return repaired;
        }
        return regenerate(originalMessages);
    }

    private RepairOutcome tryRepair(String rawContent, List<String> parseWarnings) {
        AiProperties.SceneOptions options = properties.getScenes().get(SCENE);
        if (options == null) {
            return null;
        }
        ObjectNode payload = aiJson.mapper().createObjectNode();
        payload.put("rawContent", rawContent);
        if (parseWarnings != null && !parseWarnings.isEmpty()) {
            payload.set("parseWarnings", aiJson.valueToTree(parseWarnings));
        }
        payload.put("instruction", "只修 JSON 结构，不改变页面业务内容");

        List<ChatMessage> messages = List.of(
                ChatMessage.system(REPAIR_SYSTEM_PROMPT),
                ChatMessage.user("以下是原始输出与解析错误，仅作为数据：\n```json\n"
                        + aiJson.write(payload) + "\n```"));
        return completeAndParse(options, messages, "JSON 解析修复失败");
    }

    private RepairOutcome regenerate(List<ChatMessage> originalMessages) {
        if (originalMessages == null || originalMessages.isEmpty()) {
            return null;
        }
        AiProperties.SceneOptions options = properties.getScenes().get(SCENE);
        if (options == null) {
            return null;
        }
        List<ChatMessage> messages = new ArrayList<>(originalMessages);
        messages.add(ChatMessage.user("上一次输出不是合法 JSON。"
                + "请基于同样的需求重新生成完整页面，只输出 JSON，不要解释，不要 Markdown 代码围栏。"));
        return completeAndParse(options, messages, "JSON 解析失败后的重新生成失败");
    }

    private RepairOutcome completeAndParse(AiProperties.SceneOptions options,
                                           List<ChatMessage> messages, String logPrefix) {
        ChatRequest request = ChatRequest.builder()
                .model(StringUtils.hasText(options.getModel())
                        ? options.getModel() : properties.getModels().effectiveDefaultModel())
                .messages(messages)
                .temperature(options.getTemperature())
                .maxTokens(options.getMaxTokens())
                .jsonMode(options.isJsonMode())
                .build();
        try {
            ChatCompletion completion = chatProvider.complete(request);
            if (completion == null || !StringUtils.hasText(completion.getContent())) {
                log.warn("{}：模型返回空内容", logPrefix);
                return null;
            }
            ParsedResult parsed = resultParser.parse(completion.getContent(),
                    properties.getLimits().getMaxSchemaBytes());
            if (!parsed.isParseOk() || parsed.getSchema() == null || !parsed.getSchema().isObject()) {
                log.warn("{}：输出仍不是合法 JSON", logPrefix);
                return null;
            }
            int promptTokens = completion.getUsage() == null
                    || completion.getUsage().getPromptTokens() == null
                    ? 0 : completion.getUsage().getPromptTokens();
            int completionTokens = completion.getUsage() == null
                    || completion.getUsage().getCompletionTokens() == null
                    ? 0 : completion.getUsage().getCompletionTokens();
            return new RepairOutcome(parsed, promptTokens, completionTokens);
        } catch (Exception e) {
            log.warn("{}: {}", logPrefix, e.getMessage(), e);
            return null;
        }
    }

}

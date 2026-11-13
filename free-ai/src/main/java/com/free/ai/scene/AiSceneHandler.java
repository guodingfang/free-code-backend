package com.free.ai.scene;

import com.free.ai.client.chat.ChatMessage;
import com.free.ai.model.dto.ChatStreamDTO;
import com.free.ai.service.support.ParsedResult;

import java.util.List;

/**
 * 一个 AI 场景 = 一套 prompt + 解析规则。新增场景只需注册 Bean、加配置和 prompt，Controller 不变。
 */
public interface AiSceneHandler {

    String code();

    String displayName();

    String systemPromptPath();

    List<ChatMessage> buildMessages(ChatStreamDTO dto, List<ChatMessage> history);

    ParsedResult parse(String content, int maxSchemaBytes);

    /** 页面生成/修改需要 context.pageSchema；其它结构化场景由各自 context 字段驱动 */
    default boolean requiresPageSchema() {
        return false;
    }

    /**
     * 输出是否为 PageSchema，决定生成后是否需要跑 {@code PageSchemaValidator}。
     * Plan / 结构化场景为 false。
     */
    default boolean producesPageSchema() {
        return false;
    }

    /** prompt 内容版本，写入 meta/消息，便于排查输出变化 */
    String promptVersion();
}

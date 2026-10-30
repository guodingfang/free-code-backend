package com.free.ai.model.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ChatStreamDTO {

    /** 不传则新建会话 */
    private String conversationId;

    @NotBlank(message = "scene 不能为空")
    private String scene;

    @NotBlank(message = "message 不能为空")
    @Size(max = 60000, message = "message 不能超过 60000 字符")
    private String message;

    /** 缺省取 context.pageSchema.pageId */
    private String pageId;

    @NotNull(message = "context 不能为空")
    @Valid
    private ChatContextDTO context;
}

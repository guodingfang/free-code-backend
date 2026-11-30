package com.free.ai.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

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

    @Schema(description = "参考图 id 列表：先调 /api/ai/images/upload 获取。"
            + "图片只用于理解需求，不会写进生成的 PageSchema")
    @Size(max = 4, message = "最多 4 张参考图")
    private List<String> imageIds;

    /**
     * 本次注入的「已知缺陷」片段，由 {@code AssetGateway} 在服务内填好。
     * <p>
     * <b>为什么用 {@code @JsonIgnore}</b>：这是服务端算出来的内容，客户端不该能写。
     * 允许外部传等于给了调用方一个"改写系统提示"的通道 —— 而这个字段会被原样拼进
     * 每一次生成的 prompt，比 message 更靠后、更容易被模型当成指令。
     * <p>
     * <b>为什么不直接改 {@code message}</b>：{@code message} 会被持久化成用户消息、
     * 会上报进范例池（{@code ExemplarReporter} 拿 {@code state.userPrompt} 当检索键）。
     * 一旦把注入内容拼进去，用户消息就变长了、范例池的检索键也被污染了 ——
     * 历史上变体注入就是这么错的。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String addendum;
}

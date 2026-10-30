package com.free.ai.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RenameConversationDTO {

    @NotBlank(message = "id 不能为空")
    private String id;

    @NotBlank(message = "title 不能为空")
    @Size(max = 100, message = "title 不能超过 100 字符")
    private String title;
}

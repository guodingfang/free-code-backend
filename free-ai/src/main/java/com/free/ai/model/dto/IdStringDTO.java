package com.free.ai.model.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class IdStringDTO {

    @NotBlank(message = "id 不能为空")
    private String id;
}

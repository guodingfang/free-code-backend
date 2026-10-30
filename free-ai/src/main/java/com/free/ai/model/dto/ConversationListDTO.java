package com.free.ai.model.dto;

import lombok.Data;

@Data
public class ConversationListDTO {

    private Integer page = 1;
    private Integer pageSize = 20;
    /** 可选：page_generate / page_modify */
    private String scene;
    private String pageId;
}

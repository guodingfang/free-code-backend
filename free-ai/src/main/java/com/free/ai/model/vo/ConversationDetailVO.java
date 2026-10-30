package com.free.ai.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class ConversationDetailVO {

    private ConversationVO conversation;
    private List<MessageVO> messages;
    private boolean hasMore;
}

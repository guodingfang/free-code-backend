package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.model.dto.EmbeddingRebuildDTO;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.service.EmbeddingService;
import com.free.knowledge.service.TaskHandler;
import com.free.knowledge.service.support.TaskTypes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class EmbeddingRebuildTaskHandler implements TaskHandler {

    private final EmbeddingService embeddingService;
    private final ObjectMapper objectMapper;

    @Override
    public String taskType() {
        return TaskTypes.EMBEDDING_REBUILD;
    }

    @Override
    public void execute(RqTask task) throws Exception {
        EmbeddingRebuildDTO dto = task.getPayloadJson() == null || task.getPayloadJson().isBlank()
                ? new EmbeddingRebuildDTO()
                : objectMapper.readValue(task.getPayloadJson(), EmbeddingRebuildDTO.class);
        if (dto.getDocumentId() == null) {
            dto.setDocumentId(task.getBizId());
        }
        embeddingService.rebuild(dto, task.getCreatedBy(), task.getOperator());
    }
}

package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.model.dto.DocumentReindexDTO;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.TaskHandler;
import com.free.knowledge.service.support.TaskTypes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class DocumentReindexTaskHandler implements TaskHandler {

    private final DocumentService documentService;
    private final ObjectMapper objectMapper;

    @Override
    public String taskType() {
        return TaskTypes.DOCUMENT_REINDEX;
    }

    @Override
    public void execute(RqTask task) throws Exception {
        DocumentReindexDTO dto = task.getPayloadJson() == null || task.getPayloadJson().isBlank()
                ? new DocumentReindexDTO()
                : objectMapper.readValue(task.getPayloadJson(), DocumentReindexDTO.class);
        dto.setId(task.getBizId());
        documentService.reindex(dto, task.getCreatedBy(), task.getOperator());
    }
}

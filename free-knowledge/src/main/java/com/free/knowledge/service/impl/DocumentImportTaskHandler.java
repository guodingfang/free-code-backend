package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.model.dto.DocumentImportDTO;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.TaskHandler;
import com.free.knowledge.service.TaskService;
import com.free.knowledge.service.support.TaskTypes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class DocumentImportTaskHandler implements TaskHandler {

    private final DocumentService documentService;
    private final ObjectMapper objectMapper;
    private final TaskService taskService;

    @Override
    public String taskType() {
        return TaskTypes.DOCUMENT_IMPORT;
    }

    @Override
    public void execute(RqTask task) throws Exception {
        if (task.getPayloadJson() == null || task.getPayloadJson().isBlank()) {
            throw new IllegalArgumentException("document_import 缺少 payload");
        }
        DocumentImportDTO dto = objectMapper.readValue(task.getPayloadJson(), DocumentImportDTO.class);
        if (task.getBizId() != null && task.getBizId() > 0 && dto.getDocumentId() == null) {
            dto.setDocumentId(task.getBizId());
        }
        taskService.updateProgress(task.getId(), 10, "importing");
        documentService.importDocument(dto, task.getCreatedBy(), task.getOperator());
        taskService.updateProgress(task.getId(), 90, "finalizing");
    }
}

package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.model.dto.PageIndexRebuildDTO;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.service.PageIndexService;
import com.free.knowledge.service.TaskHandler;
import com.free.knowledge.service.TaskService;
import com.free.knowledge.service.support.TaskTypes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PageIndexRebuildTaskHandler implements TaskHandler {

    private final PageIndexService pageIndexService;
    private final ObjectMapper objectMapper;
    private final TaskService taskService;

    @Override
    public String taskType() {
        return TaskTypes.PAGE_INDEX_REBUILD;
    }

    @Override
    public void execute(RqTask task) throws Exception {
        PageIndexRebuildDTO dto = task.getPayloadJson() == null || task.getPayloadJson().isBlank()
                ? new PageIndexRebuildDTO()
                : objectMapper.readValue(task.getPayloadJson(), PageIndexRebuildDTO.class);
        dto.setPageId(task.getBizId());
        if (dto.getModuleId() == null) {
            dto.setModuleId(task.getModuleId());
        }
        taskService.updateProgress(task.getId(), 10, "indexing");
        pageIndexService.rebuild(dto, task.getCreatedBy(), task.getOperator());
        taskService.updateProgress(task.getId(), 90, "finalizing");
    }
}

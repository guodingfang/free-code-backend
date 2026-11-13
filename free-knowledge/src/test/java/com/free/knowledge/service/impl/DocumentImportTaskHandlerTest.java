package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.model.dto.DocumentImportDTO;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.TaskService;
import com.free.knowledge.service.TaskService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DocumentImportTaskHandlerTest {

    @Test
    void convertsPayloadAndDelegatesImport() throws Exception {
        DocumentService documentService = mock(DocumentService.class);
        DocumentImportTaskHandler handler = new DocumentImportTaskHandler(documentService, new ObjectMapper(), mock(TaskService.class));
        RqTask task = new RqTask();
        task.setBizId(10L);
        task.setCreatedBy(2L);
        task.setOperator("user2");
        task.setPayloadJson("{\"title\":\"t\",\"contentMd\":\"# hello\"}");

        handler.execute(task);

        ArgumentCaptor<DocumentImportDTO> captor = ArgumentCaptor.forClass(DocumentImportDTO.class);
        verify(documentService).importDocument(captor.capture(), eq(2L), eq("user2"));
        assertThat(captor.getValue().getDocumentId()).isEqualTo(10L);
        assertThat(captor.getValue().getTitle()).isEqualTo("t");
    }

    @Test
    void rejectsMissingPayload() {
        DocumentImportTaskHandler handler = new DocumentImportTaskHandler(mock(DocumentService.class), new ObjectMapper(), mock(TaskService.class));
        RqTask task = new RqTask();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> handler.execute(task))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("payload");
    }
}

package com.free.ai.controller;

import com.free.ai.model.document.AiPageDraftDoc;
import com.free.ai.model.dto.ChatStreamDTO;
import com.free.ai.model.dto.PageGenerateDTO;
import com.free.ai.service.AiChatService;
import com.free.ai.service.PagePlanService;
import com.free.ai.support.AiJson;
import com.free.common.security.UserContext;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 按规划生成时必须把模块带到 ChatStreamDTO：生成请求本身没有 moduleId 字段，
 * 不补的话 free-ai 取物料 / 参考页时模块为空，物料注入直接跳过。
 */
class AiPageControllerTest {

    private final PagePlanService pagePlanService = mock(PagePlanService.class);
    private final AiChatService aiChatService = mock(AiChatService.class);
    private final AiJson aiJson = new AiJson();
    private final AiPageController controller =
            new AiPageController(pagePlanService, aiChatService, aiJson);
    private final HttpServletResponse response = mock(HttpServletResponse.class);

    @BeforeEach
    void setUp() {
        UserContext.set(9L, "tester");
        when(aiChatService.stream(any(), eq(9L))).thenReturn(new SseEmitter());
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private AiPageDraftDoc confirmedDraft(String moduleId) {
        AiPageDraftDoc draft = new AiPageDraftDoc();
        draft.setId("d1");
        draft.setUserId("9");
        draft.setPageId("p1");
        draft.setModuleId(moduleId);
        draft.setStatus("confirmed");
        draft.setPlanJson("{\"summary\":\"x\",\"sections\":[]}");
        return draft;
    }

    private ChatStreamDTO capturedStream(PageGenerateDTO dto) {
        controller.generate(dto, response);
        ArgumentCaptor<ChatStreamDTO> captor = ArgumentCaptor.forClass(ChatStreamDTO.class);
        verify(aiChatService).stream(captor.capture(), eq(9L));
        return captor.getValue();
    }

    @Test
    void generateFallsBackToDraftModuleId() {
        when(pagePlanService.getOwned("d1", 9L))
                .thenReturn(confirmedDraft("2112373170365976578"));
        PageGenerateDTO dto = new PageGenerateDTO();
        dto.setPlanId("d1");

        ChatStreamDTO stream = capturedStream(dto);

        assertThat(stream.getContext().getExtra().get("moduleId").asText())
                .isEqualTo("2112373170365976578");
        assertThat(stream.getScene()).isEqualTo("page_generate_from_plan");
    }

    @Test
    void generatePrefersRequestModuleId() {
        when(pagePlanService.getOwned("d1", 9L))
                .thenReturn(confirmedDraft("2112373170365976578"));
        PageGenerateDTO dto = new PageGenerateDTO();
        dto.setPlanId("d1");
        dto.setModuleId("999");

        ChatStreamDTO stream = capturedStream(dto);

        assertThat(stream.getContext().getExtra().get("moduleId").asText()).isEqualTo("999");
    }
}

package com.free.ai.service.support;

import com.free.ai.config.AiProperties;
import com.free.ai.model.dto.ChatStreamDTO;
import com.free.ai.scene.AiSceneHandler;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChatContextPreparerTest {

    private final AiProperties properties = new AiProperties();
    private final AiJson aiJson = new AiJson();
    private final ChatContextPreparer preparer = new ChatContextPreparer(
            properties, aiJson, mock(com.free.ai.client.knowledge.ComponentCatalogProvider.class),
            mock(com.free.ai.semantic.ComponentCatalogEnricher.class));

    @Test
    void resolvesPageIdAndModuleIdFromContext() {
        ChatStreamDTO dto = new ChatStreamDTO();
        dto.setPageId(" 42 ");
        dto.setContext(new com.free.ai.model.dto.ChatContextDTO());
        dto.getContext().getExtra().put("moduleId", aiJson.read("\"7\""));

        assertThat(preparer.pageId(dto)).isEqualTo("42");
        assertThat(preparer.moduleId(dto)).isEqualTo(7L);
    }

    @Test
    void allowsPlanToGenerateSceneSwitch() {
        assertThat(preparer.compatibleScene("page_generate_from_plan", "page_plan")).isTrue();
        assertThat(preparer.compatibleScene("page_generate_from_plan", "page_modify")).isFalse();
    }

    @Test
    void rejectsMissingPageSchemaWhenSceneRequiresIt() {
        AiSceneHandler scene = mock(AiSceneHandler.class);
        when(scene.requiresPageSchema()).thenReturn(true);
        ChatStreamDTO dto = new ChatStreamDTO();
        dto.setContext(new com.free.ai.model.dto.ChatContextDTO());
        dto.setMessage("生成页面");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> preparer.validate(dto, scene))
                .hasMessageContaining("pageSchema");
    }
}

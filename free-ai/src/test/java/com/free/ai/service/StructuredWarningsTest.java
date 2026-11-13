package com.free.ai.service;
import com.free.ai.service.support.StructuredWarnings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StructuredWarningsTest {

    @Test
    void mapsKnownWarningsToCodes() {
        JsonNode warnings = StructuredWarnings.build(JsonNodeFactory.instance, List.of(
                "原始输出不是合法 JSON，已自动修复为完整 JSON，请复核",
                "元素 TabPanelPage_1 直接挂在 Tabs 下，已自动补中间层 Tab（Tab_auto_1）",
                "已移除 2 个未定义字典引用，避免编辑器加载失败",
                "资源不可达: free-page"
        ));

        assertThat(warnings).hasSize(4);
        assertThat(warnings.get(0).path("code").asText()).isEqualTo("JSON_REPAIRED");
        assertThat(warnings.get(0).path("severity").asText()).isEqualTo("warning");
        assertThat(warnings.get(1).path("code").asText()).isEqualTo("TAB_INSERTED");
        assertThat(warnings.get(2).path("code").asText()).isEqualTo("DICT_REF_REMOVED");
        assertThat(warnings.get(3).path("code").asText()).isEqualTo("RESOURCE_UNREACHABLE");
    }

    @Test
    void returnsEmptyArrayForNull() {
        assertThat(StructuredWarnings.build(JsonNodeFactory.instance, null)).isEmpty();
    }
}

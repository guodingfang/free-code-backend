package com.free.ai.scene;

import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.prompt.PromptService;
import com.free.ai.service.support.ResultParser;
import com.free.ai.support.AiJson;
import org.springframework.stereotype.Component;

/**
 * 修复场景：可经 /api/ai/chat/stream 手动触发，也供生成链路内部复用 prompt。
 */
@Component
public class PageRepairScene extends BasePageScene {

    public PageRepairScene(PromptService prompts, ResultParser resultParser, AiJson aiJson,
                           ComponentCatalogProvider componentCatalogProvider) {
        super(prompts, resultParser, aiJson, componentCatalogProvider);
    }

    @Override
    public String code() {
        return "page_repair";
    }

    @Override
    public String displayName() {
        return "页面校验修复";
    }

    @Override
    public String systemPromptPath() {
        return "prompts/page-repair/system.md";
    }
}

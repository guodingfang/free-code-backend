package com.free.ai.scene;

import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.prompt.PromptService;
import com.free.ai.service.support.ResultParser;
import com.free.ai.support.AiJson;
import org.springframework.stereotype.Component;

@Component
public class PageGenerateScene extends BasePageScene {

    public PageGenerateScene(PromptService prompts, ResultParser resultParser, AiJson aiJson,
                             ComponentCatalogProvider componentCatalogProvider) {
        super(prompts, resultParser, aiJson, componentCatalogProvider);
    }

    @Override
    public String code() {
        return "page_generate";
    }

    @Override
    public String displayName() {
        return "页面生成";
    }

    @Override
    public String systemPromptPath() {
        return "prompts/page-generate/system.md";
    }
}

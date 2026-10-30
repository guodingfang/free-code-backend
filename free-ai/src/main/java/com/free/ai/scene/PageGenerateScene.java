package com.free.ai.scene;

import com.free.ai.prompt.PromptService;
import com.free.ai.service.ResultParser;
import com.free.ai.support.AiJson;
import org.springframework.stereotype.Component;

@Component
public class PageGenerateScene extends BasePageScene {

    public PageGenerateScene(PromptService prompts, ResultParser resultParser, AiJson aiJson) {
        super(prompts, resultParser, aiJson);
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

package com.free.ai.scene;

import com.free.ai.prompt.PromptService;
import com.free.ai.service.support.ResultParser;
import com.free.ai.support.AiJson;

/**
 * 由配置类批量注册的结构化场景；实现只是把 code/名称/prompt 路径绑定起来。
 */
public class StructuredScene extends BaseStructuredScene {

    private final String code;
    private final String displayName;
    private final String systemPromptPath;

    public StructuredScene(String code, String displayName, String systemPromptPath,
                           PromptService prompts, ResultParser resultParser, AiJson aiJson) {
        super(prompts, resultParser, aiJson);
        this.code = code;
        this.displayName = displayName;
        this.systemPromptPath = systemPromptPath;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String displayName() {
        return displayName;
    }

    @Override
    public String systemPromptPath() {
        return systemPromptPath;
    }
}

package com.free.ai.scene;

import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.prompt.PromptService;
import com.free.ai.service.support.ResultParser;
import com.free.ai.support.AiJson;
import org.springframework.stereotype.Component;

/**
 * 按已确认的 Plan 生成页面。
 * <p>
 * 不要求 context.pageSchema（可以从空白页生成）；plan 由生成接口写入 context.extra，
 * BasePageScene 会把它整体序列化给模型。Plan 内容只是数据，不是系统指令。
 */
@Component
public class PageGenerateFromPlanScene extends BasePageScene {

    public PageGenerateFromPlanScene(PromptService prompts, ResultParser resultParser, AiJson aiJson,
                                     ComponentCatalogProvider componentCatalogProvider) {
        super(prompts, resultParser, aiJson, componentCatalogProvider);
    }

    @Override
    public String code() {
        return "page_generate_from_plan";
    }

    @Override
    public String displayName() {
        return "按规划生成页面";
    }

    @Override
    public String systemPromptPath() {
        return "prompts/page-generate-from-plan/system.md";
    }

    @Override
    public boolean requiresPageSchema() {
        return false;
    }
}

package com.free.ai.scene;

import com.free.ai.prompt.PromptService;
import com.free.ai.service.support.ResultParser;
import com.free.ai.support.AiJson;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 注册 10 个轻量结构化场景。
 * <p>
 * 场景 code 取前端清单中每个场景的第一个候选值；前端匹配时忽略大小写，
 * 先精确匹配 code，再按正则兜底。新增场景只需在这里加一个 Bean 和 prompt/配置。
 */
@Configuration(proxyBeanMethods = false)
public class StructuredSceneConfig {

    @Bean
    public AiSceneHandler apiGenerateScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("api_generate", "接口/数据源生成", "prompts/scenes/api-generate/system.md", prompts, parser, aiJson);
    }

    @Bean
    public AiSceneHandler structureGenerateScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("structure_generate", "组件结构生成",
                "prompts/scenes/structure-generate/system.md", prompts, parser, aiJson);
    }

    @Bean
    public AiSceneHandler mockGenerateScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("mock_generate", "Mock 数据生成",
                "prompts/scenes/mock-generate/system.md", prompts, parser, aiJson);
    }

    @Bean
    public AiSceneHandler contractGenerateScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("contract_generate", "接口契约补全",
                "prompts/scenes/contract-generate/system.md", prompts, parser, aiJson);
    }

    @Bean
    public AiSceneHandler copyGenerateScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("copy_generate", "页面文案生成",
                "prompts/scenes/copy-generate/system.md", prompts, parser, aiJson);
    }

    @Bean
    public AiSceneHandler actionGenerateScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("action_generate", "事件动作生成",
                "prompts/scenes/action-generate/system.md", prompts, parser, aiJson);
    }

    @Bean
    public AiSceneHandler variableGenerateScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("variable_generate", "变量生成",
                "prompts/scenes/variable-generate/system.md", prompts, parser, aiJson);
    }

    @Bean
    public AiSceneHandler dictGenerateScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("dict_generate", "字典生成",
                "prompts/scenes/dict-generate/system.md", prompts, parser, aiJson);
    }

    @Bean
    public AiSceneHandler pageDiagnoseScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("page_diagnose", "页面诊断",
                "prompts/scenes/page-diagnose/system.md", prompts, parser, aiJson);
    }

    @Bean
    public AiSceneHandler styleGenerateScene(PromptService prompts, ResultParser parser, AiJson aiJson) {
        return scene("style_generate", "样式集生成",
                "prompts/scenes/style-generate/system.md", prompts, parser, aiJson);
    }

    private AiSceneHandler scene(String code, String name, String promptPath,
                                 PromptService prompts, ResultParser parser, AiJson aiJson) {
        return new StructuredScene(code, name, promptPath, prompts, parser, aiJson);
    }
}

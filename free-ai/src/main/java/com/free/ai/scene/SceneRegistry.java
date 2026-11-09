package com.free.ai.scene;

import com.free.ai.config.AiProperties;
import com.free.ai.prompt.PromptService;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 启动时校验场景与配置/prompt 一致，避免运行到一半才发现缺文件。
 */
@Slf4j
@Component
public class SceneRegistry {

    private final Map<String, AiSceneHandler> scenes;

    public SceneRegistry(List<AiSceneHandler> handlers,
                         AiProperties properties,
                         PromptService prompts) {
        Map<String, AiSceneHandler> map = new LinkedHashMap<>();
        List<String> allowedModels = properties.getModels().getAllowed() == null
                ? List.of()
                : properties.getModels().getAllowed().stream().filter(StringUtils::hasText).toList();
        for (AiSceneHandler handler : handlers) {
            String code = handler.code();
            if (map.put(code, handler) != null) {
                throw new IllegalStateException("AI 场景 code 重复: " + code);
            }
            AiProperties.SceneOptions options = properties.getScenes().get(code);
            if (options == null) {
                throw new IllegalStateException("缺少 ai.scenes." + code + " 配置");
            }
            if (!prompts.exists(handler.systemPromptPath())) {
                throw new IllegalStateException("场景 " + code + " 的 prompt 不存在: " + handler.systemPromptPath());
            }
            String model = StringUtils.hasText(options.getModel())
                    ? options.getModel() : properties.getModels().effectiveDefaultModel();
            if (allowedModels != null && !allowedModels.isEmpty() && !allowedModels.contains(model)) {
                throw new IllegalStateException("场景 " + code + " 的模型不在 ai.models.allowed 中: " + model);
            }
        }
        this.scenes = Collections.unmodifiableMap(map);
        log.info("已注册 AI 场景: {}", map.keySet());
    }

    public AiSceneHandler get(String code) {
        AiSceneHandler handler = scenes.get(code);
        if (handler == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的 AI 场景: " + code);
        }
        return handler;
    }

    public Collection<AiSceneHandler> all() {
        return scenes.values();
    }
}

package com.free.ai.prompt;

import com.free.ai.support.HashUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Prompt 文件加载与缓存。文件是 classpath 资源，启动后不热更新；改完需重启。
 */
@Component
public class PromptService {

    private final Map<String, String> contentCache = new ConcurrentHashMap<>();
    private final Map<String, String> versionCache = new ConcurrentHashMap<>();

    public String get(String path) {
        return contentCache.computeIfAbsent(path, this::load);
    }

    public boolean exists(String path) {
        return new ClassPathResource(path).exists();
    }

    public String version(String path) {
        return versionCache.computeIfAbsent(path, key -> HashUtils.sha256Hex(get(key)).substring(0, 12));
    }

    private String load(String path) {
        ClassPathResource resource = new ClassPathResource(path);
        if (!resource.exists()) {
            throw new IllegalStateException("Prompt 文件不存在: " + path);
        }
        try (InputStream inputStream = resource.getInputStream()) {
            return StreamUtils.copyToString(inputStream, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取 Prompt 文件失败: " + path, e);
        }
    }
}

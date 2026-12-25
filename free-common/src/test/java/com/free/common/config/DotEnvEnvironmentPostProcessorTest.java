package com.free.common.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 本地 .env 自动加载：IDE 直接 Run 启动类时也要拿到 KNOWLEDGE_INTERNAL_TOKEN / embedding 配置，
 * 不能只靠 scripts/run-*.ps1 注入（否则「脚本启动正常、IDE 启动后不可用」）。
 */
class DotEnvEnvironmentPostProcessorTest {

    @TempDir
    Path dir;

    @Test
    void readsValuesSkipsCommentsAndStripsQuotes() throws IOException {
        Path file = dir.resolve(".env");
        Files.writeString(file, String.join("\n",
                "# 本地配置 注释行里的 KEY=value 不算",
                "KNOWLEDGE_EMBEDDING_ENABLED=true",
                "QUOTED=\"a b\"",
                "SINGLE='x'",
                "export EXPORTED=1",
                "EMPTY=",
                "NOT A PAIR"));

        Map<String, Object> values = DotEnvEnvironmentPostProcessor.read(file);

        assertThat(values)
                .containsEntry("KNOWLEDGE_EMBEDDING_ENABLED", "true")
                .containsEntry("QUOTED", "a b")
                .containsEntry("SINGLE", "x")
                .containsEntry("EXPORTED", "1")
                .containsEntry("EMPTY", "")
                .hasSize(5)
                .doesNotContainKey("NOT");
    }

    @Test
    void dotEnvSitsBetweenSystemEnvironmentAndConfigFiles() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                Map.of("FROM_ENV", "env")));
        environment.getPropertySources().addLast(new MapPropertySource("applicationConfig",
                Map.of("FROM_ENV", "config", "FROM_DOTENV", "config")));

        DotEnvEnvironmentPostProcessor.apply(environment,
                Map.of("FROM_ENV", "dotenv", "FROM_DOTENV", "dotenv"));

        assertThat(environment.getProperty("FROM_ENV")).isEqualTo("env");
        assertThat(environment.getProperty("FROM_DOTENV")).isEqualTo("dotenv");
    }

    @Test
    void envLocalOverridesEnv() throws IOException {
        Path dotEnv = dir.resolve(".env");
        Files.writeString(dotEnv, "KNOWLEDGE_EMBEDDING_BASE_URL=http://ollama:11434/v1\nA=1\n");
        Files.writeString(dir.resolve(".env.local"), "KNOWLEDGE_EMBEDDING_BASE_URL=http://localhost:11434/v1\n");

        Map<String, Object> values = DotEnvEnvironmentPostProcessor.loadValues(dotEnv);

        assertThat(values)
                .containsEntry("KNOWLEDGE_EMBEDDING_BASE_URL", "http://localhost:11434/v1")
                .containsEntry("A", "1");
    }

    @Test
    void locateFindsNearestDotEnvWalkingUp() throws IOException {
        String previous = System.getProperty("user.dir");
        try {
            Files.writeString(dir.resolve(".env"), "A=1\n");
            Path nested = Files.createDirectories(dir.resolve("module/target/classes"));
            System.setProperty("user.dir", nested.toString());

            assertThat(DotEnvEnvironmentPostProcessor.locate()).isEqualTo(dir.resolve(".env").toAbsolutePath().normalize());
        } finally {
            if (previous == null) {
                System.clearProperty("user.dir");
            } else {
                System.setProperty("user.dir", previous);
            }
        }
    }

    @Test
    void locateReturnsNullWhenNoDotEnv() throws IOException {
        String previous = System.getProperty("user.dir");
        try {
            Path nested = Files.createDirectories(dir.resolve("empty-module"));
            System.setProperty("user.dir", nested.toString());
            System.setProperty("free.dotenv.file", "");

            assertThat(DotEnvEnvironmentPostProcessor.locate()).isNull();
        } finally {
            System.clearProperty("free.dotenv.file");
            if (previous == null) {
                System.clearProperty("user.dir");
            } else {
                System.setProperty("user.dir", previous);
            }
        }
    }
}

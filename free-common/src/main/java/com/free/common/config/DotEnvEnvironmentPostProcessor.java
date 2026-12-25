package com.free.common.config;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 启动时自动加载仓库根目录的 {@code .env}（本地开发配置）。
 * <p>
 * 为什么需要它：仓库的本地配置（KNOWLEDGE_INTERNAL_TOKEN、KNOWLEDGE_EMBEDDING_*、
 * QDRANT_*、AI_API_KEY 等）只存在 gitignored 的 {@code .env} 里，scripts/run-*.ps1
 * 会把它注入进程环境；但用 IDE（OpenIDEA / IntelliJ）直接 Run 启动类时不会加载它，
 * 于是同一份代码「脚本启动正常、IDE 启动后 embedding 未启用 / 内部接口 1002」。
 * 把 .env 作为一等配置源后，任何启动方式行为一致，不用再靠人记得用哪个脚本。
 * <p>
 * 优先级：系统环境变量（含进程环境、-D 系统属性）&gt; .env &gt; application.yml。
 * 与把 .env 注入进程环境的效果一致；显式 export 的环境变量永远优先。
 * <p>
 * 只做本地开发兜底：文件不存在（生产容器）时什么都不做。
 * 可用 {@code -Dfree.dotenv.enabled=false} 关闭，{@code -Dfree.dotenv.file=<path>} 指定文件。
 * 同目录下若有 {@code .env.local}（宿主机启动专用覆盖，同样 gitignored），会叠加在 .env 之上。
 */
public class DotEnvEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private final Log log;
    /** 静态解析方法里的告警用（读文件失败等，非启动主日志） */
    private static final Log STATIC_LOG = LogFactory.getLog(DotEnvEnvironmentPostProcessor.class);

    static final String SOURCE_NAME = "freeDotEnv";
    private static final String SYSTEM_ENVIRONMENT = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
    private static final int MAX_SEARCH_DEPTH = 6;

    public DotEnvEnvironmentPostProcessor(DeferredLogFactory logFactory) {
        // 延迟日志：EPP 阶段日志系统还没初始化，直接用 LogFactory 打的字会丢
        this.log = logFactory.getLog(DotEnvEnvironmentPostProcessor.class);
    }

    @Override
    public int getOrder() {
        // 在 ConfigDataEnvironmentPostProcessor（加载 application.yml，HIGHEST_PRECEDENCE + 10）
        // 之后执行，才能把 .env 插到系统环境变量与配置文件之间。
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!Boolean.parseBoolean(System.getProperty("free.dotenv.enabled", "true"))) {
            return;
        }
        // Maven 单测保持干净，不受本机 .env 影响（否则测试结果取决于开发者本地文件）
        if (System.getProperty("surefire.test.class.path") != null) {
            return;
        }
        Path dotEnv = locate();
        if (dotEnv == null) {
            return;
        }
        Path dotEnvLocal = dotEnv.resolveSibling(".env.local");
        Map<String, Object> values = loadValues(dotEnv);
        if (values.isEmpty()) {
            return;
        }
        apply(environment, values);
        log.info("已加载本地环境变量文件 " + dotEnv
                + (Files.isRegularFile(dotEnvLocal) ? " + .env.local" : "")
                + "（" + values.size() + " 项；系统环境变量优先）");
    }

    /**
     * 从 {@code free.dotenv.file}，或者当前工作目录逐级向上找最近的 {@code .env}。
     * OpenIDEA 启动服务时的工作目录是仓库根（已验证），直接命中；从模块目录启动也能向上找到。
     */
    static Path locate() {
        String explicit = System.getProperty("free.dotenv.file");
        if (StringUtils.hasText(explicit)) {
            Path path = Path.of(explicit).toAbsolutePath().normalize();
            return Files.isRegularFile(path) ? path : null;
        }
        Path dir = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        for (int depth = 0; depth <= MAX_SEARCH_DEPTH && dir != null; depth++) {
            Path candidate = dir.resolve(".env");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        return null;
    }

    /** 解析 KEY=VALUE 文本（跳过空行/注释/# 注释行，去掉成对引号；不做 ${} 展开）。 */
    static Map<String, Object> read(Path file) {
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            STATIC_LOG.warn("读取 " + file + " 失败，跳过: " + e.getMessage());
            return values;
        }
        for (String raw : lines) {
            String line = raw;
            if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                line = line.substring(1);
            }
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("export ")) {
                line = line.substring(7).strip();
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).strip();
            if (!key.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                continue;
            }
            String value = line.substring(eq + 1).strip();
            if (value.length() >= 2
                    && ((value.startsWith("\"") && value.endsWith("\""))
                    || (value.startsWith("'") && value.endsWith("'")))) {
                value = value.substring(1, value.length() - 1);
            }
            values.put(key, value);
        }
        return values;
    }

    /** .env 加上同目录 .env.local 的覆盖结果（.env.local 优先）。 */
    static Map<String, Object> loadValues(Path dotEnv) {
        Map<String, Object> values = new LinkedHashMap<>(read(dotEnv));
        Path local = dotEnv.resolveSibling(".env.local");
        if (Files.isRegularFile(local)) {
            values.putAll(read(local));
        }
        return values;
    }

    /** 把解析结果放到「系统环境变量之后、配置文件之前」，系统环境变量仍然优先。 */
    static void apply(ConfigurableEnvironment environment, Map<String, Object> values) {
        MapPropertySource source = new MapPropertySource(SOURCE_NAME, values);
        if (environment.getPropertySources().contains(SYSTEM_ENVIRONMENT)) {
            environment.getPropertySources().addAfter(SYSTEM_ENVIRONMENT, source);
        } else {
            environment.getPropertySources().addLast(source);
        }
    }
}

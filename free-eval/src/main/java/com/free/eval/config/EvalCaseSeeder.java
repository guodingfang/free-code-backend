package com.free.eval.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.eval.service.EvalCaseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;

/**
 * 冷启动播种：库里没有用例集时，从 classpath 的 {@code eval/golden-set.json} 导入一份。
 * <p>
 * 为什么需要它：原来这件事由 {@code scripts/eval/import-cases.mjs} 完成 ——
 * 一个新建的库要先手工跑 Node 脚本才有题可测。迁移之后不该再依赖 Node，
 * 但种子文件本身必须留着：**没有它就是"新环境没有任何用例"**，
 * 评测跑起来会 0 条、看板全空，而人是看不出"少了一步手工操作"的。
 * <p>
 * 只在**库为空**时播种：已有数据时绝不覆盖，否则一次重启就会把线上调过的题冲回初始版本。
 */
@Slf4j
@Component
@RequiredArgsConstructor
// 必须晚于 MongoEvalIndexConfig：先有唯一索引，播种的插入才受约束保护
@Order(Ordered.LOWEST_PRECEDENCE - 10)
public class EvalCaseSeeder implements ApplicationRunner {

    private static final String SEED_PATH = "eval/golden-set.json";

    private final EvalCaseService evalCaseService;
    private final ObjectMapper objectMapper;

    @Override
    public void run(ApplicationArguments args) {
        try {
            java.util.Map<String, Object> active = evalCaseService.activeSetView();
            if (active != null && !isBlank(active.get("samples"))) {
                log.info("用例集已存在（{}），跳过播种", active.get("version"));
                return;
            }
            try (InputStream in = new ClassPathResource(SEED_PATH).getInputStream()) {
                JsonNode seed = objectMapper.readTree(in);
                JsonNode samples = seed.get("samples");
                if (samples == null || !samples.isArray() || samples.isEmpty()) {
                    log.warn("种子文件 {} 里没有 samples，跳过播种", SEED_PATH);
                    return;
                }
                evalCaseService.importSet(seed, "bootstrap", true);
                log.info("已从 {} 播种用例集 {}（{} 条）", SEED_PATH,
                        seed.path("version").asText(""), samples.size());
            }
        } catch (Exception e) {
            // 播种失败不该让服务起不来：评测可以不跑，但 API 还得能用
            log.warn("用例集播种失败（不影响启动，可稍后用 /api/ai/eval/cases/import 手工导入）：{}",
                    e.getMessage());
        }
    }

    private static boolean isBlank(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof JsonNode node) {
            return node.isMissingNode() || node.isNull() || (node.isArray() && node.isEmpty());
        }
        return String.valueOf(value).isBlank();
    }
}

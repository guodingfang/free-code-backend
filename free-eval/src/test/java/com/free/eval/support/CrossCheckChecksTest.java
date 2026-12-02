package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.common.schema.SchemaFacts;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 判定交叉验证：对同一批 schema + 同一批 expect，导出 Java 侧的逐条检查结果。
 * <p>
 * 输入两样：
 * <ul>
 *   <li>{@code EVAL_CROSSCHECK_DIR} —— schema 目录（文件名即 caseId）；</li>
 *   <li>{@code EVAL_CROSSCHECK_EXPECT} —— 用例 expect 的 JSON 文件（caseId → expect）。</li>
 * </ul>
 * 输出 {@code target/crosscheck-checks.json}，由外部脚本与历史 JS 结果比对。
 * <p>
 * 刻意不在 Java 里断言"和 JS 一致"：那只能证明 Java 自洽。真正的等价性必须有外部参照物。
 */
class CrossCheckChecksTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void dumpCheckResults() throws Exception {
        String dir = System.getenv("EVAL_CROSSCHECK_DIR");
        String expectFile = System.getenv("EVAL_CROSSCHECK_EXPECT");
        if (dir == null || dir.isBlank() || !Files.isDirectory(Paths.get(dir))
                || expectFile == null || expectFile.isBlank() || !Files.exists(Paths.get(expectFile))) {
            System.out.println("[crosscheck] 未提供 EVAL_CROSSCHECK_DIR / EVAL_CROSSCHECK_EXPECT，跳过");
            return;
        }
        JsonNode expects = MAPPER.readTree(Files.readString(Paths.get(expectFile)));
        // 接口前缀：历史脚本里写死 /api/newEnergyShaanxi/，现在由判据提供
        String prefixes = System.getenv("EVAL_CROSSCHECK_URL_PREFIXES");
        List<String> urlPrefixes = new ArrayList<>();
        if (prefixes != null && !prefixes.isBlank()) {
            for (String item : prefixes.split(",")) {
                if (!item.isBlank()) {
                    urlPrefixes.add(item.trim());
                }
            }
        }

        ArrayNode output = JsonNodeFactory.instance.arrayNode();
        for (Path schemaPath : CrossCheckFixture.listSchemas(Paths.get(dir))) {
            String caseId = schemaPath.getFileName().toString().replace(".json", "");
            JsonNode schema = MAPPER.readTree(Files.readString(schemaPath));
            JsonNode expect = expects.path(caseId);
            if (expect.isMissingNode()) {
                continue;
            }
            output.add(runCase(caseId, schema, expect, urlPrefixes));
        }

        Path out = Paths.get("target", "crosscheck-checks.json");
        Files.createDirectories(out.getParent());
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(out.toFile(), output);
        System.out.println("[crosscheck] 已导出 " + output.size() + " 条用例的判定结果到 "
                + out.toAbsolutePath());
    }

    private ObjectNode runCase(String caseId, JsonNode schema, JsonNode expect,
                               List<String> urlPrefixes) {
        SchemaFacts facts = SchemaFacts.of(schema);
        facts.markDataComponents(ExpectAssertions.defaultDataComponentTypes());
        // metrics 断言看的是整份 done 文本，历史口径是"提交给模型的 Plan 里提到指标码"
        facts.setRawPayloadText(expect.path("__planText").asText(""));

        Map<String, Boolean> checks = new LinkedHashMap<>();
        // 无条件的两个
        checks.put(ExpectAssertions.HAS_DATA_SOURCE, ExpectAssertions.hasDataSource(facts).ok());
        if (facts.dataComponents() > 0) {
            checks.put(ExpectAssertions.DATA_BINDING, ExpectAssertions.dataBinding(facts).ok());
        }
        // expect 翻译后的全部断言
        for (ExpectAssertions.NamedCheck named : ExpectAssertions.translate(expect, urlPrefixes)) {
            List<CapabilityRuleEngine.Check> result =
                    CapabilityRuleEngine.run(single(named.check()), facts);
            checks.put(named.name(), !result.isEmpty() && result.get(0).ok());
        }
        ObjectNode row = JsonNodeFactory.instance.objectNode().put("caseId", caseId);
        ObjectNode checkNode = row.putObject("checks");
        checks.forEach(checkNode::put);
        return row;
    }

    private JsonNode single(ObjectNode check) {
        ArrayNode array = JsonNodeFactory.instance.arrayNode();
        array.add(check);
        return array;
    }
}

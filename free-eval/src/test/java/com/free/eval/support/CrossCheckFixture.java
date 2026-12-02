package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.common.schema.SchemaFacts;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把一批真实 schema 的「事实快照」导出成 JSON，供 JS 侧逐字段对照。
 * <p>
 * 迁移最大的风险不是"写不出来"，而是"搬过去之后判定悄悄变了"。
 * 断言原来只存在于 Node 的 {@code schemaIndex()} + {@code evaluate()} 里，
 * 改成 Java 之后如果结论不同，必须在**切流之前**发现 ——
 * 切流之后才发现，看到的就是"看板上的数忽然不一样，没人知道哪个对"。
 * <p>
 * 这里只导出**事实**（不做判定）：事实一致，判定才可能是同一件事。
 */
final class CrossCheckFixture {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 与历史脚本一致的数据组件集合（apply-smoke 与 schemaIndex 用的都是这一套） */
    static final Set<String> DATA_COMPONENT_TYPES = Set.of(
            "DataCard", "MetricCard", "ChartPro", "BarChart", "ColumnChart",
            "LineChart", "PieChart", "TablePro", "Table", "List");

    private CrossCheckFixture() {
    }

    static List<Map<String, Object>> factsOf(Path dir) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Path file : listSchemas(dir)) {
            JsonNode schema = MAPPER.readTree(Files.readString(file));
            rows.add(snapshot(file.getFileName().toString().replace(".json", ""), schema));
        }
        return rows;
    }

    /** 目录下全部 *.json，按文件名排序（保证两边遍历顺序一致） */
    static List<Path> listSchemas(Path dir) throws Exception {
        File[] files = dir.toFile().listFiles((d, name) -> name.endsWith(".json"));
        if (files == null) {
            return List.of();
        }
        List<File> sorted = new ArrayList<>(List.of(files));
        sorted.sort(java.util.Comparator.comparing(File::getName));
        List<Path> result = new ArrayList<>();
        for (File file : sorted) {
            result.add(file.toPath());
        }
        return result;
    }

    /** 单份 schema 的事实快照；字段名与 JS 侧 schemaIndex 的产物一一对应 */
    static Map<String, Object> snapshot(String caseId, JsonNode schema) {
        SchemaFacts facts = SchemaFacts.of(schema);
        facts.markDataComponents(DATA_COMPONENT_TYPES);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("caseId", caseId);
        row.put("types", new ArrayList<>(facts.types()));
        row.put("childPairs", new ArrayList<>(facts.childPairs()));
        row.put("seriesTypes", new ArrayList<>(facts.seriesTypes()));
        // 历史口径的三个数
        row.put("tableColumns", facts.tableProColumnCount());
        row.put("selectWithOptions", facts.selectWithOptions());
        row.put("dataCards", facts.dataCardCount());
        row.put("chartGrids", facts.chartGrids());
        row.put("dataComponents", facts.dataComponents());
        row.put("boundDataComponents", facts.boundDataComponents());
        row.put("urls", new ArrayList<>(facts.apiUrls()));
        row.put("dataSources", new ArrayList<>(facts.dataSourceCodes()));
        row.put("dicts", new ArrayList<>(facts.dictTypes()));
        // 历史 var:* 只看"声明过的"
        row.put("variables", new ArrayList<>(facts.declaredVariableCodes()));
        row.put("styleKeys", new ArrayList<>(facts.styleKeys()));
        return row;
    }

    /** 把 union 用不到的重复集合做个轻量去重包装（避免 Set 实现差异影响序列化顺序） */
    static Set<String> stable(Set<String> input) {
        return new LinkedHashSet<>(input);
    }
}

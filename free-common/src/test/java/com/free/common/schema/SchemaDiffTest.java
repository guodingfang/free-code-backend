package com.free.common.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 结构事实与差分。
 * <p>
 * <b>这一层的验收标准只有一条</b>：{@code removed} 与 {@code added} 的方向不能搞反。
 * 因为 {@code removed} 会派生成 {@code forbiddenTypes}（"不要这个"），
 * {@code added} 会派生成 {@code requiredTypes}（"要这个"）—— 方向反了，
 * 派生出来的题会把人删掉的东西变成必须有的东西，而那种错误在页面上完全看不出来。
 */
class SchemaDiffTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static SchemaFacts facts(String json) {
        try {
            return SchemaFacts.of(MAPPER.readTree(json));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** AI 初稿：容器 + 查询表单 + 表格 + 3 个按钮 */
    private static final String AI_SCHEMA = """
            {"elementsMap": {
              "root": {"id": "root", "type": "PageContainer"},
              "f":    {"id": "f",    "type": "SearchForm"},
              "t":    {"id": "t",    "type": "TablePro", "config": {"props": {"columns": [
                        {"field": "a"}, {"field": "b"}, {"field": "c"}]}}},
              "b1":   {"id": "b1",   "type": "Button"},
              "b2":   {"id": "b2",   "type": "Button"},
              "b3":   {"id": "b3",   "type": "Button"}
            }}
            """;

    /** 最终版：人删光了 Button、加了一个 Pagination、表格列改成 5 列 */
    private static final String FINAL_SCHEMA = """
            {"elementsMap": {
              "root": {"id": "root", "type": "PageContainer"},
              "f":    {"id": "f",    "type": "SearchForm"},
              "t":    {"id": "t",    "type": "TablePro", "config": {"props": {"columns": [
                        {"field": "a"}, {"field": "b"}, {"field": "c"},
                        {"field": "d"}, {"field": "e"}]}}},
              "p":    {"id": "p",    "type": "Pagination"}
            }}
            """;

    /** ★ 核心：人删掉的东西必须落在 removed，人补上的必须落在 added */
    @Test
    void directionIsRemovedThenAdded() {
        SchemaDiff diff = SchemaDiff.of(facts(AI_SCHEMA), facts(FINAL_SCHEMA));

        assertThat(diff.typesRemoved()).containsExactly("Button");
        assertThat(diff.typesAdded()).containsExactly("Pagination");
        // 交集不能出现在任何一边
        assertThat(diff.typesRemoved()).doesNotContain("TablePro", "SearchForm");
        assertThat(diff.typesAdded()).doesNotContain("TablePro", "SearchForm");
        assertThat(diff.columnDelta()).isEqualTo(2);
    }

    /** 摘要必须说清方向：人是"删掉"还是"补上"，派生出的断言完全相反 */
    @Test
    void summaryStatesDirection() {
        SchemaDiff diff = SchemaDiff.of(facts(AI_SCHEMA), facts(FINAL_SCHEMA));
        assertThat(diff.summary())
                .contains("人删掉了 Button")
                .contains("人补上了 Pagination");
    }

    /** 两份一致 → 空差分，且 magnitude=0（质量页的"改动幅度"靠它） */
    @Test
    void identicalSchemasYieldEmptyDiff() {
        SchemaDiff diff = SchemaDiff.of(facts(FINAL_SCHEMA), facts(FINAL_SCHEMA));
        assertThat(diff.isEmpty()).isTrue();
        assertThat(diff.magnitude()).isZero();
        assertThat(diff.summary()).isEqualTo("无结构改动");
    }

    /**
     * 没有初稿（手搭页面）→ 空差分。
     * <p>
     * 不能把最终版的所有东西算成 added —— 那会派生出一堆"人补上了 X"的假断言，
     * 而实际上是"我们压根没有初稿可比"。
     */
    @Test
    void missingAiDraftYieldsEmptyDiff() {
        assertThat(SchemaDiff.of(null, facts(FINAL_SCHEMA)).isEmpty()).isTrue();
        assertThat(SchemaDiff.of(facts(AI_SCHEMA), null).isEmpty()).isTrue();
        assertThat(SchemaDiff.of(null, facts(FINAL_SCHEMA)).magnitude()).isZero();
    }

    /** 只比结构：同一套元素，只是 id 变了 / 顺序变了 → 不算改动 */
    @Test
    void layoutAndOrderDoNotCount() {
        String reordered = """
                {"elementsMap": {
                  "z1": {"id": "z1", "type": "PageContainer"},
                  "z2": {"id": "z2", "type": "SearchForm"},
                  "z3": {"id": "z3", "type": "TablePro", "config": {"props": {"columns": [
                            {"field": "a"}, {"field": "b"}, {"field": "c"}]}}},
                  "z4": {"id": "z4", "type": "Button"},
                  "z5": {"id": "z5", "type": "Button"},
                  "z6": {"id": "z6", "type": "Button"}
                }}
                """;
        SchemaDiff diff = SchemaDiff.of(facts(AI_SCHEMA), facts(reordered));
        assertThat(diff.isEmpty()).isTrue();
        assertThat(diff.typesRemoved()).isEmpty();
        assertThat(diff.typesAdded()).isEmpty();
    }

    /** 数量变化单独给 delta，不混进 magnitude（两种口径混在一起会失去可比性） */
    @Test
    void countChangesAreDeltasNotMagnitude() {
        String moreCards = """
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "c1": {"id": "c1", "type": "DataCard"},
                  "c2": {"id": "c2", "type": "DataCard"}
                }}
                """;
        String oneCard = """
                {"elementsMap": {
                  "root": {"id": "root", "type": "PageContainer"},
                  "c1": {"id": "c1", "type": "DataCard"}
                }}
                """;
        SchemaDiff diff = SchemaDiff.of(facts(oneCard), facts(moreCards));
        assertThat(diff.dataCardDelta()).isEqualTo(1);
        // 类型集合没变（都是 DataCard）→ magnitude 不含它
        assertThat(diff.magnitude()).isZero();
        assertThat(diff.isEmpty()).isFalse();
    }

    // ------------------------------------------------------------------ 序列化往返

    /**
     * facts 要落库成 JSON 再读回来做 diff。
     * <p>
     * 往返必须无损 —— 一旦漂移，采集时算的 diff 和候选生成时算的 diff 就会不一致，
     * 而这种不一致极难发现（两边看起来都对）。
     */
    @Test
    void factsRoundTripIsLossless() {
        SchemaFacts original = facts(FINAL_SCHEMA);
        SchemaFacts restored = SchemaFacts.fromMap(original.toMap());

        assertThat(restored.types()).isEqualTo(original.types());
        assertThat(restored.countOfType("TablePro")).isEqualTo(original.countOfType("TablePro"));
        assertThat(restored.columnCount()).isEqualTo(original.columnCount());
        assertThat(restored.tableProColumnCount()).isEqualTo(original.tableProColumnCount());
        assertThat(restored.dataCardCount()).isEqualTo(original.dataCardCount());
        assertThat(restored.chartGrids()).isEqualTo(original.chartGrids());
        assertThat(restored.apiUrls()).isEqualTo(original.apiUrls());
        assertThat(restored.dictTypes()).isEqualTo(original.dictTypes());
        assertThat(restored.variableCodes()).isEqualTo(original.variableCodes());
        assertThat(restored.childPairs()).isEqualTo(original.childPairs());
        assertThat(restored.seriesTypes()).isEqualTo(original.seriesTypes());

        // 往返后再做 diff 必须与直接做等价
        SchemaDiff direct = SchemaDiff.of(facts(AI_SCHEMA), original);
        SchemaDiff viaMap = SchemaDiff.of(facts(AI_SCHEMA), restored);
        assertThat(viaMap.typesRemoved()).isEqualTo(direct.typesRemoved());
        assertThat(viaMap.magnitude()).isEqualTo(direct.magnitude());
    }

    /** 空 facts 的往返不能抛（手搭页面的 finalFacts 可能只有容器） */
    @Test
    void emptyFactsRoundTrip() {
        SchemaFacts empty = SchemaFacts.of(MAPPER.createObjectNode());
        SchemaFacts restored = SchemaFacts.fromMap(empty.toMap());
        assertThat(restored.types()).isEmpty();
        assertThat(SchemaFacts.fromMap(Map.of()).types()).isEmpty();
        assertThat(SchemaFacts.fromMap(null).types()).isEmpty();
    }

    /** diff 序列化后要能读出 summary —— 审核界面直接显示那句话 */
    @Test
    void diffMapCarriesSummary() {
        SchemaDiff diff = SchemaDiff.of(facts(AI_SCHEMA), facts(FINAL_SCHEMA));
        Map<String, Object> map = diff.toMap();
        assertThat(map.get("summary")).asString().contains("人删掉了 Button");
        assertThat(map.get("magnitude")).isEqualTo(diff.magnitude());
    }
}

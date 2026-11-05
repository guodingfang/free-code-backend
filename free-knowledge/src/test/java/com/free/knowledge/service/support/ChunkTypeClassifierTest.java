package com.free.knowledge.service.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChunkTypeClassifierTest {

    private final ChunkTypeClassifier classifier = new ChunkTypeClassifier();

    @Test
    void tableAlwaysWins() {
        assertThat(classifier.classify("3. 验收标准", "普通表格内容", true))
                .isEqualTo(KnowledgeConstants.CHUNK_TABLE);
    }

    @Test
    void classifiesByHeadingKeywords() {
        assertThat(classifier.classify("需求 > 1. 背景", "正文", false))
                .isEqualTo(KnowledgeConstants.CHUNK_REQUIREMENT);
        assertThat(classifier.classify("需求 > 2. 指标口径", "正文", false))
                .isEqualTo(KnowledgeConstants.CHUNK_METRIC_DEF);
        assertThat(classifier.classify("需求 > 3. 验收标准", "正文", false))
                .isEqualTo(KnowledgeConstants.CHUNK_ACCEPTANCE);
    }

    @Test
    void fallsBackToBodyKeywords() {
        assertThat(classifier.classify("其他", "本功能的验收标准如下", false))
                .isEqualTo(KnowledgeConstants.CHUNK_ACCEPTANCE);
        assertThat(classifier.classify("其他", "计算公式见附录", false))
                .isEqualTo(KnowledgeConstants.CHUNK_METRIC_DEF);
        assertThat(classifier.classify("其他", "该需求面向支行用户", false))
                .isEqualTo(KnowledgeConstants.CHUNK_REQUIREMENT);
    }

    @Test
    void defaultsToNarrative() {
        assertThat(classifier.classify("附录", "补充说明文字", false))
                .isEqualTo(KnowledgeConstants.CHUNK_NARRATIVE);
        assertThat(classifier.classify(null, null, false))
                .isEqualTo(KnowledgeConstants.CHUNK_NARRATIVE);
    }

    @Test
    void extractsMetricCodesFromText() {
        assertThat(classifier.extractMetricCodes("M001 与 MT-002、KPI_01 均有值，v1 和 H2 不算"))
                .containsExactly("M001", "MT-002", "KPI_01");
    }

    @Test
    void deduplicatesMetricCodesAndHandlesBlank() {
        assertThat(classifier.extractMetricCodes("M001 M001 M002")).containsExactly("M001", "M002");
        assertThat(classifier.extractMetricCodes(null)).isEmpty();
        assertThat(classifier.extractMetricCodes("  ")).isEmpty();
    }
}

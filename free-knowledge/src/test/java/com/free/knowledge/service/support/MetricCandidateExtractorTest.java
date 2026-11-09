package com.free.knowledge.service.support;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MetricCandidateExtractorTest {

    @Test
    void extractsExplicitMetricName() {
        List<MetricCandidateExtractor.TextCandidate> candidates =
                MetricCandidateExtractor.fromText(
                        "指标名称：中长期贷款余额（月末）。该指标按月统计。", "requirement");

        assertThat(candidates).anySatisfy(candidate -> {
            assertThat(candidate.name()).isEqualTo("中长期贷款余额（月末）");
            assertThat(candidate.confidence().doubleValue()).isEqualTo(0.90);
            assertThat(candidate.unitHint()).isEqualTo("元");
        });
    }

    @Test
    void extractsSuffixCandidatesAndStripsNoise() {
        List<MetricCandidateExtractor.TextCandidate> candidates =
                MetricCandidateExtractor.fromText(
                        "本月新增贷款余额为 100 亿元。不良贷款率不得超过 3%。大量数据需要校验。",
                        "requirement");

        List<String> names = candidates.stream()
                .map(MetricCandidateExtractor.TextCandidate::name).toList();
        assertThat(names).contains("贷款余额", "不良贷款率");
        assertThat(names).doesNotContain("大量", "数量");
        assertThat(candidates).anySatisfy(candidate -> {
            if ("不良贷款率".equals(candidate.name())) {
                assertThat(candidate.unitHint()).isEqualTo("%");
            }
        });
    }

    @Test
    void metricDefChunkGetsHigherConfidence() {
        List<MetricCandidateExtractor.TextCandidate> inDef =
                MetricCandidateExtractor.fromText("贷款余额按月统计。", "metric_def");
        List<MetricCandidateExtractor.TextCandidate> inText =
                MetricCandidateExtractor.fromText("贷款余额按月统计。", "requirement");

        assertThat(inDef).isNotEmpty();
        assertThat(inText).isNotEmpty();
        assertThat(inDef.get(0).confidence()).isGreaterThan(inText.get(0).confidence());
    }

    @Test
    void deduplicatesSameNameWithinText() {
        List<MetricCandidateExtractor.TextCandidate> candidates =
                MetricCandidateExtractor.fromText(
                        "贷款余额需要统计。贷款余额也要展示。", "requirement");

        long count = candidates.stream()
                .filter(candidate -> "贷款余额".equals(candidate.name())).count();
        assertThat(count).isEqualTo(1);
    }

    @Test
    void normalizeRemovesSpacesAndPunctuation() {
        assertThat(MetricCandidateExtractor.normalize("贷款余额（月末）"))
                .isEqualTo("贷款余额月末");
        assertThat(MetricCandidateExtractor.normalize("  Average Price  "))
                .isEqualTo("averageprice");
    }
}

package com.free.knowledge.service.support;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 切块类型判定与指标编码抽取。
 * <p>
 * 规则故意保持简单、可单测：标题关键词优先于正文，表格单独成类。
 * P1 若引入向量检索，chunkType 仍会作为过滤条件，不能随意改语义。
 */
@Component
public class ChunkTypeClassifier {

    private static final List<String> ACCEPTANCE_KEYWORDS =
            List.of("验收", "通过标准", "接受标准", "测试用例", "预期结果");
    private static final List<String> METRIC_KEYWORDS =
            List.of("指标", "口径", "定义", "计算公式", "公式", "度量", "单位", "维度");
    private static final List<String> REQUIREMENT_KEYWORDS =
            List.of("需求", "背景", "目标", "范围", "用户故事", "功能说明", "业务规则");

    /** M001 / MT-001 / KPI_01 这类指标编码；要求至少两位数字，避免命中 v1 / H2 等 */
    private static final Pattern METRIC_CODE_PATTERN =
            Pattern.compile("\\b[A-Z]{1,5}[-_]?\\d{2,6}\\b");

    private static final int METRIC_CODE_LIMIT = 20;

    public String classify(String headingPath, String text, boolean table) {
        if (table) {
            return KnowledgeConstants.CHUNK_TABLE;
        }
        String heading = headingPath == null ? "" : headingPath;
        if (containsAny(heading, ACCEPTANCE_KEYWORDS)) {
            return KnowledgeConstants.CHUNK_ACCEPTANCE;
        }
        if (containsAny(heading, METRIC_KEYWORDS)) {
            return KnowledgeConstants.CHUNK_METRIC_DEF;
        }
        if (containsAny(heading, REQUIREMENT_KEYWORDS)) {
            return KnowledgeConstants.CHUNK_REQUIREMENT;
        }

        String sample = text == null ? "" : text.substring(0, Math.min(text.length(), 300));
        if (containsAny(sample, ACCEPTANCE_KEYWORDS)) {
            return KnowledgeConstants.CHUNK_ACCEPTANCE;
        }
        if (containsAny(sample, METRIC_KEYWORDS)) {
            return KnowledgeConstants.CHUNK_METRIC_DEF;
        }
        if (containsAny(sample, REQUIREMENT_KEYWORDS)) {
            return KnowledgeConstants.CHUNK_REQUIREMENT;
        }
        return KnowledgeConstants.CHUNK_NARRATIVE;
    }

    public List<String> extractMetricCodes(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        Set<String> codes = new LinkedHashSet<>();
        Matcher matcher = METRIC_CODE_PATTERN.matcher(text);
        while (matcher.find() && codes.size() < METRIC_CODE_LIMIT) {
            codes.add(matcher.group().toUpperCase(Locale.ROOT));
        }
        return new ArrayList<>(codes);
    }

    private boolean containsAny(String source, List<String> keywords) {
        for (String keyword : keywords) {
            if (source.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}

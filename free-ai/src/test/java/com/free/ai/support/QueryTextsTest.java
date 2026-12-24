package com.free.ai.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * page_generate_from_plan 的检索/选规则查询文本：把已确认规划的业务语义拼进来。
 */
class QueryTextsTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void appendsSummarySectionsComponentsAndInteractions() throws Exception {
        var plan = mapper.readTree("""
                {"summary":"做一个基数管理页面",
                 "sections":[{"title":"查询区","intent":"按年份筛选",
                   "components":[{"type":"SearchForm","name":"搜索表单"},{"type":"TablePro"}],
                   "interactions":["点击查询刷新表格"]}]}
                """);

        String query = QueryTexts.withPlan("请按已确认的规划生成完整 PageSchema", plan);

        assertThat(query)
                .contains("请按已确认的规划生成完整 PageSchema")
                .contains("做一个基数管理页面")
                .contains("查询区")
                .contains("SearchForm")
                .contains("TablePro")
                .contains("点击查询刷新表格");
    }

    @Test
    void keepsMessageWhenPlanMissingOrNotAnObject() throws Exception {
        assertThat(QueryTexts.withPlan("原始需求", null)).isEqualTo("原始需求");
        assertThat(QueryTexts.withPlan("原始需求", mapper.readTree("\"字符串\""))).isEqualTo("原始需求");
        assertThat(QueryTexts.withPlan("原始需求", mapper.readTree("{}"))).isEqualTo("原始需求");
    }

    @Test
    void handlesNullMessage() throws Exception {
        var plan = mapper.readTree("{\"summary\":\"做一个交易单元页面\"}");
        String query = QueryTexts.withPlan(null, plan);
        assertThat(query).isEqualTo("做一个交易单元页面");
    }

    @Test
    void truncatesToSearchFriendlyLimit() throws Exception {
        String longSummary = "很长的需求描述".repeat(200);
        var plan = mapper.readTree("{\"summary\":\"" + longSummary + "\"}");
        String query = QueryTexts.withPlan("请按已确认的规划生成完整 PageSchema", plan);
        assertThat(query.length()).isLessThanOrEqualTo(QueryTexts.MAX_CHARS);
        assertThat(query).startsWith("请按已确认的规划生成完整 PageSchema");
    }

    /** 原始消息本身超过上限时原样保留：关键词闸门不能因为检索限长而漏词 */
    @Test
    void neverTruncatesOriginalMessage() throws Exception {
        String message = "需求描述".repeat(200) + "末尾关键词";
        var plan = mapper.readTree("{\"summary\":\"做一个交易单元页面\"}");
        String query = QueryTexts.withPlan(message, plan);
        assertThat(query).isEqualTo(message);
        assertThat(query).endsWith("末尾关键词");
    }
}

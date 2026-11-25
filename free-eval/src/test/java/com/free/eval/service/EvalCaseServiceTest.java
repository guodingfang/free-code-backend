package com.free.eval.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.eval.model.document.AiEvalCaseSet;
import com.free.eval.repository.AiEvalCaseSetRepository;
import com.free.eval.service.impl.EvalCaseServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 单条用例的增删（前端编辑入口的后端支撑）。
 * <p>
 * 重点锁住两条「宁可报错也不产出坏数据」的规则：
 * 没有需求原文的用例测不出任何东西；删空用例集会让「生效版本」看起来正常但其实不可用。
 */
class EvalCaseServiceTest {

    private final AiEvalCaseSetRepository repository = mock(AiEvalCaseSetRepository.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final EvalCaseServiceImpl service =
            new EvalCaseServiceImpl(repository, mapper);

    private AiEvalCaseSet setWith(String version, String samplesJson) {
        AiEvalCaseSet set = new AiEvalCaseSet();
        set.setId("id-1");
        set.setVersion(version);
        set.setSamplesJson(samplesJson);
        set.setSampleCount(2);
        set.setActive(Boolean.TRUE);
        return set;
    }

    private ObjectNode sample(String id, String prompt) {
        ObjectNode node = mapper.createObjectNode();
        node.put("id", id);
        node.put("name", "用例 " + id);
        if (prompt != null) {
            node.put("prompt", prompt);
        }
        return node;
    }

    private void givenActive(String samplesJson) {
        AiEvalCaseSet set = setWith("p2-test", samplesJson);
        when(repository.findFirstByActiveTrueOrderByUpdatedAtDesc()).thenReturn(Optional.of(set));
        when(repository.findByVersion(anyString())).thenReturn(Optional.of(set));
        when(repository.save(any(AiEvalCaseSet.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void appendsNewSample() {
        givenActive("[{\"id\":\"G01\",\"prompt\":\"做一个页面\"}]");

        var result = service.upsertSample(null, sample("G02", "做一个表格页"), "tester");

        assertThat(result.get("created")).isEqualTo(true);
        assertThat(result.get("sampleCount")).isEqualTo(2);
        assertThat(result.get("version")).isEqualTo("p2-test");
    }

    @Test
    void overwritesExistingSampleById() {
        givenActive("[{\"id\":\"G01\",\"prompt\":\"旧需求\"},{\"id\":\"G02\",\"prompt\":\"另一个\"}]");

        var result = service.upsertSample(null, sample("G01", "新需求"), "tester");

        assertThat(result.get("created")).isEqualTo(false);
        // 覆盖不新增条数
        assertThat(result.get("sampleCount")).isEqualTo(2);
    }

    @Test
    void rejectsSampleWithoutPrompt() {
        givenActive("[{\"id\":\"G01\",\"prompt\":\"做一个页面\"}]");

        assertThatThrownBy(() -> service.upsertSample(null, sample("G03", null), "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("prompt");
    }

    @Test
    void rejectsSampleWithoutId() {
        givenActive("[{\"id\":\"G01\",\"prompt\":\"做一个页面\"}]");

        assertThatThrownBy(() -> service.upsertSample(null, sample("", "需求"), "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("id");
    }

    @Test
    void deletesExistingSample() {
        givenActive("[{\"id\":\"G01\",\"prompt\":\"a\"},{\"id\":\"G02\",\"prompt\":\"b\"}]");

        var result = service.deleteSample(null, "G01", "tester");

        assertThat(result.get("deleted")).isEqualTo(true);
        assertThat(result.get("sampleCount")).isEqualTo(1);
    }

    @Test
    void refusesToEmptyTheCaseSet() {
        givenActive("[{\"id\":\"G01\",\"prompt\":\"a\"}]");

        assertThatThrownBy(() -> service.deleteSample(null, "G01", "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("最后一条");
    }

    @Test
    void rejectsUnknownSampleOnDelete() {
        givenActive("[{\"id\":\"G01\",\"prompt\":\"a\"},{\"id\":\"G02\",\"prompt\":\"b\"}]");

        assertThatThrownBy(() -> service.deleteSample(null, "G99", "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不存在");
    }

    /** 库为空时给出可执行的提示，而不是 NPE */
    @Test
    void explainsWhenNoActiveCaseSet() {
        when(repository.findFirstByActiveTrueOrderByUpdatedAtDesc()).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.upsertSample(null, sample("G01", "需求"), "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("没有生效用例集");
    }

    /** 解析不了的历史 JSON 不能让保存直接崩：当作空集合继续（结果里会体现） */
    @Test
    void toleratesBrokenSamplesJson() {
        givenActive("not-json");

        var result = service.upsertSample(null, sample("G01", "需求"), "tester");

        assertThat(result.get("sampleCount")).isEqualTo(1);
        assertThat(result.get("created")).isEqualTo(true);
    }

    @Test
    void sumOfSamplesMatchesWrittenJson() throws Exception {
        givenActive("[{\"id\":\"G01\",\"prompt\":\"a\"}]");

        service.upsertSample(null, sample("G02", "b"), "tester");

        JsonNode captured = null;
        // 从 mock 的 save 调用里取回真实写入的 JSON，确认条数与数组长度一致
        var captor = org.mockito.ArgumentCaptor.forClass(AiEvalCaseSet.class);
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        AiEvalCaseSet saved = captor.getValue();
        captured = mapper.readTree(saved.getSamplesJson());
        assertThat(captured.size()).isEqualTo(2);
        assertThat(saved.getSampleCount()).isEqualTo(2);
        assertThat(List.of("G01", "G02"))
                .containsExactly(captured.get(0).get("id").asText(), captured.get(1).get("id").asText());
    }
}

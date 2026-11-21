package com.free.knowledge.service.impl;

import com.free.knowledge.mapper.RqComponentCapabilityMapper;
import com.free.knowledge.model.document.ComponentObservationDoc;
import com.free.knowledge.repository.ComponentObservationRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 偏差判定的口径。
 * <p>
 * 这段逻辑的价值不在代码复杂，而在**不误报**：
 * 第一次跑观测报告时，87 条 {@code Col.span}（声明 number、实测 integer）这类假偏差
 * 把真正的 {@code Title.level} 挤到了后面 —— 报告一旦有噪音就没人看。
 */
class ComponentObservationServiceImplTest {

    private ComponentObservationServiceImpl service(List<ComponentObservationDoc> rows) {
        ComponentObservationRepository repository = org.mockito.Mockito.mock(
                ComponentObservationRepository.class);
        org.mockito.Mockito.when(repository.findTop500ByOrderBySampleCountDesc()).thenReturn(rows);
        // 契约表不可用 -> liveDeclaredTypes() 返回空表，退回上报时的快照，正好测「判定规则本身」
        RqComponentCapabilityMapper mapper = org.mockito.Mockito.mock(
                RqComponentCapabilityMapper.class);
        org.mockito.Mockito.when(mapper.selectList(
                org.mockito.ArgumentMatchers.any())).thenThrow(new RuntimeException("no db"));
        return new ComponentObservationServiceImpl(repository, mapper);
    }

    private ComponentObservationDoc row(String type, String prop, String declared,
                                        String dominant, int samples) {
        ComponentObservationDoc doc = new ComponentObservationDoc();
        doc.setComponentType(type);
        doc.setPropPath(prop);
        doc.setDeclaredType(declared);
        doc.setDominantType(dominant);
        doc.setSampleCount(samples);
        // dominantType 为 null 表示「写法混乱」，此时 typeCounts 里没有主导项
        doc.setTypeCounts(dominant == null
                ? Map.of("string", samples / 2, "integer", samples - samples / 2)
                : Map.of(dominant, samples));
        return doc;
    }

    @Test
    void integerIsAcceptedByNumber() {
        // 与校验器 matchesType 一致：number 接受整数，这类不是偏差
        List<Map<String, Object>> conflicts = service(List.of(
                row("Col", "span", "number", "integer", 87)
        )).conflicts(3, 50);

        assertTrue(conflicts.isEmpty(), "number ← integer 不该报偏差");
    }

    @Test
    void stringDeclaredButIntegerObservedIsConflict() {
        List<Map<String, Object>> conflicts = service(List.of(
                row("Title", "level", "string", "integer", 40)
        )).conflicts(3, 50);

        assertEquals(1, conflicts.size());
        assertEquals("Title", conflicts.get(0).get("componentType"));
        assertEquals("string", conflicts.get(0).get("declaredType"));
        assertEquals("integer", conflicts.get(0).get("observedType"));
    }

    @Test
    void lowSampleIsNotReported() {
        List<Map<String, Object>> conflicts = service(List.of(
                row("Empty", "imageSize", "string", "integer", 2)
        )).conflicts(10, 50);

        assertTrue(conflicts.isEmpty(), "样本不足不下结论");
    }

    @Test
    void unresolvedDominantTypeIsSkipped() {
        // dominantType 为 null 表示「写法混乱」（主类型占比不足 80%），不据此改契约
        List<Map<String, Object>> conflicts = service(List.of(
                row("Select", "size", "string", null, 40)
        )).conflicts(3, 50);

        assertTrue(conflicts.isEmpty());
    }

    @Test
    void statsCountsOnlyReportedConflicts() {
        Map<String, Object> stats = service(List.of(
                row("Col", "span", "number", "integer", 87),
                row("Title", "level", "string", "integer", 40),
                row("Empty", "imageSize", "string", "integer", 2)
        )).stats();

        assertEquals(1, stats.get("conflictCount"),
                "只算样本达标的偏差，与 /knowledge/conflicts 默认口径一致");
        assertEquals(3, stats.get("observationCount"));
    }
}

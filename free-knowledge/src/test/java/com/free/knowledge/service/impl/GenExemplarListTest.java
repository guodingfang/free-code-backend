package com.free.knowledge.service.impl;

import com.free.common.exception.BusinessException;
import com.free.knowledge.model.document.GenExemplarDoc;
import com.free.knowledge.model.dto.ExemplarListDTO;
import com.free.knowledge.model.vo.ExemplarVO;
import com.free.knowledge.repository.GenExemplarRepository;
import com.free.knowledge.service.support.PageSchemaExtractor;
import com.free.common.core.PageResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * 范例池浏览：分页列表（不返回 schema）、过滤（关键词/模块/来源/启用）、详情（含完整 schema）。
 */
@ExtendWith(MockitoExtension.class)
class GenExemplarListTest {

    @Mock
    private GenExemplarRepository repository;

    private GenExemplarServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new GenExemplarServiceImpl(repository, new PageSchemaExtractor());
    }

    @Test
    void listReturnsAllByDefaultSortedByQualityThenHits() {
        when(repository.findAll()).thenReturn(List.of(
                doc("id_low", "低质量", "user", 0.8, 5, true, 3),
                doc("id_high", "高质量", "user", 1.0, 0, true, 2),
                doc("id_high_more_hits", "高质量多命中", "eval", 1.0, 9, false, 4)));

        PageResult<ExemplarVO> result = service.list(new ExemplarListDTO());

        assertThat(result.getTotal()).isEqualTo(3);
        assertThat(result.getList()).extracting(ExemplarVO::getId)
                .containsExactly("id_high_more_hits", "id_high", "id_low");
        assertThat(result.getList().get(0).getSchema()).isNull();
        assertThat(result.getList().get(0).getSchemaHash()).isNull();
        assertThat(result.getList().get(0).getSummary()).isEqualTo("摘要-高质量多命中");
        assertThat(result.getList().get(0).getElementTypes()).containsExactly("SearchForm", "TablePro");
    }

    @Test
    void listFiltersByKeywordModuleSourceAndEnabled() {
        List<GenExemplarDoc> all = new ArrayList<>();
        GenExemplarDoc a = doc("id_a", "营收总览", "user", 1.0, 1, true, 1);
        a.setModuleId(10L);
        a.setSummary("营收");
        GenExemplarDoc b = doc("id_b", "营收明细", "eval", 0.9, 1, true, 1);
        b.setModuleId(20L);
        GenExemplarDoc c = doc("id_c", "持仓总览", "user", 0.9, 1, false, 1);
        c.setModuleId(10L);
        all.add(a);
        all.add(b);
        all.add(c);
        when(repository.findAll()).thenReturn(all);

        ExemplarListDTO dto = new ExemplarListDTO();
        dto.setKeyword("营收");
        dto.setModuleId(10L);
        dto.setSource("user");
        dto.setEnabled(true);
        PageResult<ExemplarVO> result = service.list(dto);

        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getList().get(0).getId()).isEqualTo("id_a");
    }

    @Test
    void listKeywordMatchesSummaryTooAndIgnoresCase() {
        GenExemplarDoc a = doc("id_a", "做一个页面", "user", 1.0, 0, true, 1);
        a.setSummary("Revenue 总览");
        when(repository.findAll()).thenReturn(List.of(a));

        ExemplarListDTO dto = new ExemplarListDTO();
        dto.setKeyword("revenue");
        PageResult<ExemplarVO> result = service.list(dto);

        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getList().get(0).getId()).isEqualTo("id_a");
    }

    @Test
    void listPaginatesAndCapsPageSize() {
        List<GenExemplarDoc> all = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            all.add(doc("id_" + i, "需求 " + i, "user", 1.0, 1, true, i));
        }
        when(repository.findAll()).thenReturn(all);
        ExemplarListDTO dto = new ExemplarListDTO();
        dto.setPage(2);
        dto.setPageSize(500);

        PageResult<ExemplarVO> result = service.list(dto);

        assertThat(result.getTotal()).isEqualTo(150);
        assertThat(result.getList()).hasSize(50);
    }

    @Test
    void listPageBeyondRangeReturnsEmptyButKeepsTotal() {
        when(repository.findAll()).thenReturn(List.of(doc("id_a", "a", "user", 1.0, 0, true, 1)));
        ExemplarListDTO dto = new ExemplarListDTO();
        dto.setPage(99);
        dto.setPageSize(20);

        PageResult<ExemplarVO> result = service.list(dto);

        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getList()).isEmpty();
    }

    @Test
    void detailReturnsFullSchemaAndSchemaHash() {
        GenExemplarDoc doc = doc("id_a", "营收总览", "user", 1.0, 0, true, 1);
        doc.setSchemaHash("hash_1");
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("pageName", "营收总览");
        doc.setSchema(schema);
        when(repository.findById("id_a")).thenReturn(Optional.of(doc));

        ExemplarVO vo = service.detail("id_a");

        assertThat(vo.getId()).isEqualTo("id_a");
        assertThat(vo.getSchemaHash()).isEqualTo("hash_1");
        assertThat(vo.getSchema()).isEqualTo(schema);
        assertThat(vo.getSummary()).isEqualTo("摘要-营收总览");
    }

    @Test
    void detailMissingThrowsNotFound() {
        when(repository.findById("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.detail("missing"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1100);
    }

    @Test
    void voFromListHidesSchemaButKeepsMetadata() {
        GenExemplarDoc doc = doc("id_a", "营收总览", "user", 1.0, 3, true, 1);
        doc.setSchema(Map.of("pageName", "营收总览"));
        doc.setSourceRunId("run_1");
        doc.setScene("page_generate");

        ExemplarVO listItem = ExemplarVO.from(doc, false);
        ExemplarVO detailItem = ExemplarVO.from(doc, true);

        assertThat(listItem.getSchema()).isNull();
        assertThat(listItem.getSourceRunId()).isEqualTo("run_1");
        assertThat(listItem.getScene()).isEqualTo("page_generate");
        assertThat(detailItem.getSchema()).isNotNull();
    }

    private static GenExemplarDoc doc(String id, String prompt, String source, double quality,
                                      int hitCount, boolean enabled, int dayOffset) {
        GenExemplarDoc doc = new GenExemplarDoc();
        doc.setId(id);
        doc.setPrompt(prompt);
        doc.setSummary("摘要-" + prompt);
        doc.setSource(source);
        doc.setQuality(quality);
        doc.setHitCount(hitCount);
        doc.setEnabled(enabled);
        doc.setCreatedAt(LocalDateTime.of(2026, 12, 1, 0, 0).plusDays(dayOffset));
        doc.setElementTypes(List.of("SearchForm", "TablePro"));
        doc.setComponentCount(12);
        return doc;
    }
}

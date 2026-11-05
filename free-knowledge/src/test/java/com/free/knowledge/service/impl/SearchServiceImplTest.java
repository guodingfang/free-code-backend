package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.model.dto.KnowledgeSearchDTO;
import com.free.knowledge.model.dto.KnowledgeSearchFilterDTO;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.projection.ChunkSearchHit;
import com.free.knowledge.model.vo.SearchResultVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SearchServiceImplTest {

    @Mock
    private RqChunkMapper chunkMapper;

    @Mock
    private RqDocumentMapper documentMapper;

    @InjectMocks
    private SearchServiceImpl searchService;

    @Test
    void appliesSafeDefaultsAndClampsTopK() {
        when(chunkMapper.countSearch(anyString(), any(), any(), anyList(), anyList(), anyList(),
                anyList(), any(), anyList(), any())).thenReturn(1L);
        when(chunkMapper.search(anyString(), any(), any(), anyList(), anyList(), anyList(),
                anyList(), any(), anyList(), any(), anyInt(), anyInt()))
                .thenReturn(List.of());

        KnowledgeSearchDTO dto = new KnowledgeSearchDTO();
        dto.setQuery("中长期分析");
        dto.setTopK(999);

        SearchResultVO result = searchService.search(dto);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> sensitivities = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> statuses = ArgumentCaptor.forClass(List.class);
        // topK 作为 pageSize 的兼容入参，上限 50；首页 offset=0
        verify(chunkMapper).search(eq("中长期分析"), any(), any(), anyList(),
                sensitivities.capture(), statuses.capture(), anyList(), any(), anyList(), any(), eq(0), eq(50));
        assertThat(sensitivities.getValue()).containsExactly("public", "internal");
        assertThat(statuses.getValue()).containsExactly("active");
        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getList()).isEmpty();
        assertThat(result.getFallback()).isFalse();
    }

    @Test
    void keepsExplicitSensitivityAndStatus() {
        when(chunkMapper.countSearch(anyString(), any(), any(), anyList(), anyList(), anyList(),
                anyList(), any(), anyList(), any())).thenReturn(0L);

        KnowledgeSearchFilterDTO filters = new KnowledgeSearchFilterDTO();
        filters.setSensitivity(List.of("confidential"));
        filters.setStatus(List.of("archived"));
        KnowledgeSearchDTO dto = new KnowledgeSearchDTO();
        dto.setQuery("x");
        dto.setFilters(filters);

        SearchResultVO result = searchService.search(dto);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> sensitivities = ArgumentCaptor.forClass(List.class);
        verify(chunkMapper).countSearch(eq("x"), any(), any(), anyList(), sensitivities.capture(),
                anyList(), anyList(), any(), anyList(), any());
        assertThat(sensitivities.getValue()).containsExactly("confidential");
        assertThat(result.getFallback()).isTrue();
    }

    @Test
    void rejectsUnsupportedMode() {
        KnowledgeSearchDTO dto = new KnowledgeSearchDTO();
        dto.setQuery("x");
        dto.setMode("hybrid");

        assertThatThrownBy(() -> searchService.search(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅支持 keyword")
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ResultCode.PARAM_ERROR.getCode());
    }

    @Test
    void rejectsIllegalMetricCode() {
        KnowledgeSearchFilterDTO filters = new KnowledgeSearchFilterDTO();
        filters.setMetricCodes(List.of("M001' OR 1=1"));
        KnowledgeSearchDTO dto = new KnowledgeSearchDTO();
        dto.setQuery("x");
        dto.setFilters(filters);

        assertThatThrownBy(() -> searchService.search(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("metricCode 非法");
    }

    @Test
    void dropsHitsWhenDocumentMovedToNewVersion() {
        ChunkSearchHit hit = new ChunkSearchHit();
        hit.setChunkId(1L);
        hit.setDocumentId(10L);
        hit.setScore(1.0);
        when(chunkMapper.countSearch(anyString(), any(), any(), anyList(), anyList(), anyList(),
                anyList(), any(), anyList(), any())).thenReturn(1L);
        when(chunkMapper.search(anyString(), any(), any(), anyList(), anyList(), anyList(),
                anyList(), any(), anyList(), any(), anyInt(), anyInt()))
                .thenReturn(List.of(hit));
        RqChunk chunk = new RqChunk();
        chunk.setId(1L);
        chunk.setDocumentId(10L);
        chunk.setVersion(1);
        when(chunkMapper.selectBatchIds(any())).thenReturn(List.of(chunk));
        RqDocument document = new RqDocument();
        document.setId(10L);
        document.setStatus("active");
        document.setCurrentVersion(2);
        when(documentMapper.selectBatchIds(any())).thenReturn(List.of(document));

        SearchResultVO result = searchService.search(query("x"));

        // total 是检索前的 SQL COUNT（真实分页总数），回表后发现版本漂移只丢弃条目
        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getList()).isEmpty();
        assertThat(result.getCitations()).isEmpty();
    }

    private KnowledgeSearchDTO query(String value) {
        KnowledgeSearchDTO dto = new KnowledgeSearchDTO();
        dto.setQuery(value);
        return dto;
    }
}

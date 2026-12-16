package com.free.knowledge.service.impl;

import com.free.knowledge.model.document.GenExemplarDoc;
import com.free.knowledge.repository.GenExemplarRepository;
import com.free.knowledge.service.support.PageSchemaExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GenExemplarServiceImplTest {

    @Mock
    private GenExemplarRepository repository;

    private GenExemplarServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new GenExemplarServiceImpl(repository, new PageSchemaExtractor());
    }

    @Test
    void stripsInjectedTailBeforeSavingPrompt() {
        when(repository.findByPromptSignature(anyString())).thenReturn(List.of());

        service.ingest(List.of(item("做一个营收总览页\n\n[额外要求]\n- 页面只保留一个图表网格\n", "user", "总览")));

        ArgumentCaptor<GenExemplarDoc> captor = ArgumentCaptor.forClass(GenExemplarDoc.class);
        verify(repository).save(captor.capture());
        GenExemplarDoc saved = captor.getValue();
        assertThat(saved.getPrompt()).isEqualTo("做一个营收总览页");
        assertThat(saved.getPromptSignature()).isEqualTo("做一个营收总览页");
        assertThat(saved.getSource()).isEqualTo(GenExemplarDoc.SOURCE_USER);
    }

    @Test
    void skipsNewEvalWhenSamePromptAlreadyHasTwo() {
        when(repository.findByPromptSignature(anyString()))
                .thenReturn(new ArrayList<>(List.of(existing("eval", 1.0, 0, true),
                        existing("eval", 0.9, 0, true))));

        Map<String, Object> result = service.ingest(List.of(item("做一个营收分析页", "eval", "x")));

        assertThat(result.get("written")).isEqualTo(0);
        assertThat(result.get("skipped")).isEqualTo(1);
        verify(repository, never()).save(any());
    }

    @Test
    void userReplacesLowestValueNonUserWhenPromptIsFull() {
        GenExemplarDoc keep = existing("eval", 1.0, 12, true);
        GenExemplarDoc drop = existing("eval", 0.85, 0, true);
        when(repository.findByPromptSignature(anyString()))
                .thenReturn(new ArrayList<>(List.of(keep, drop)));

        Map<String, Object> result = service.ingest(List.of(item("做一个营收分析页", "user", "y")));

        assertThat(result.get("written")).isEqualTo(1);
        assertThat(keep.getEnabled()).isTrue();
        assertThat(drop.getEnabled()).isFalse();
        ArgumentCaptor<GenExemplarDoc> captor = ArgumentCaptor.forClass(GenExemplarDoc.class);
        verify(repository, times(2)).save(captor.capture());
        GenExemplarDoc created = captor.getAllValues().get(1);
        assertThat(created.getSource()).isEqualTo(GenExemplarDoc.SOURCE_USER);
        assertThat(created.getEnabled()).isTrue();
    }

    @Test
    void userIsAlsoBlockedWhenTwoUsersAlreadyExist() {
        when(repository.findByPromptSignature(anyString()))
                .thenReturn(new ArrayList<>(List.of(existing("user", 1.0, 0, true),
                        existing("user", 0.9, 0, true))));

        Map<String, Object> result = service.ingest(List.of(item("做一个营收分析页", "user", "z")));

        assertThat(result.get("written")).isEqualTo(0);
        verify(repository, never()).save(any());
    }

    @Test
    void disabledDuplicatesDoNotCountTowardsCap() {
        when(repository.findByPromptSignature(anyString()))
                .thenReturn(new ArrayList<>(List.of(existing("eval", 1.0, 0, false),
                        existing("eval", 0.9, 0, false))));

        Map<String, Object> result = service.ingest(List.of(item("做一个营收分析页", "eval", "a")));

        assertThat(result.get("written")).isEqualTo(1);
        ArgumentCaptor<GenExemplarDoc> captor = ArgumentCaptor.forClass(GenExemplarDoc.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getEnabled()).isTrue();
    }

    @Test
    void duplicateSchemaIsStillSkipped() {
        when(repository.findBySchemaHash(anyString())).thenReturn(new GenExemplarDoc());

        Map<String, Object> result = service.ingest(List.of(item("做一个营收分析页", "user", "s")));

        assertThat(result.get("written")).isEqualTo(0);
        verify(repository, never()).save(any());
    }

    @Test
    void searchDedupesSameDemandEvenWhenOnePromptHasInjectedText() {
        GenExemplarDoc clean = doc("做一个营收总览页面，包含指标卡和趋势图", "user", 1.0);
        GenExemplarDoc dirty = doc("做一个营收总览页面，包含指标卡和趋势图\n\n[额外要求]\n- 页面只保留一个图表网格", "user", 1.0);
        when(repository.findByEnabledTrueOrderByQualityDesc()).thenReturn(List.of(clean, dirty));

        List<GenExemplarDoc> found = service.search("做一个营收总览页面，包含指标卡和趋势图", null, 3);

        assertThat(found).hasSize(1);
    }

    @Test
    void statsCountsCleanedDistinctPrompts() {
        GenExemplarDoc clean = doc("做一个营收总览页面，包含指标卡和趋势图", "user", 1.0);
        GenExemplarDoc dirty = doc("做一个营收总览页面，包含指标卡和趋势图\n\n[额外要求]\n页面只保留一个图表网格", "user", 1.0);
        when(repository.findByEnabledTrueOrderByQualityDesc()).thenReturn(List.of(clean, dirty));

        Map<String, Object> stats = service.stats();

        assertThat(stats.get("exemplarCount")).isEqualTo(2);
        assertThat(stats.get("distinctPrompts")).isEqualTo(1);
    }

    private static Map<String, Object> item(String prompt, String source, String pageName) {
        Map<String, Object> element = new LinkedHashMap<>();
        element.put("id", "el_" + pageName);
        element.put("type", "data-table");
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("pageName", pageName);
        schema.put("elementsMap", Map.of("el_" + pageName, element));
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("prompt", prompt);
        item.put("schema", schema);
        item.put("scene", "page_generate");
        item.put("source", source);
        return item;
    }

    private static GenExemplarDoc existing(String source, double quality, int hitCount, boolean enabled) {
        GenExemplarDoc doc = new GenExemplarDoc();
        doc.setSource(source);
        doc.setQuality(quality);
        doc.setHitCount(hitCount);
        doc.setEnabled(enabled);
        doc.setCreatedAt(LocalDateTime.now());
        return doc;
    }

    private static GenExemplarDoc doc(String prompt, String source, double quality) {
        GenExemplarDoc doc = new GenExemplarDoc();
        doc.setPrompt(prompt);
        doc.setSource(source);
        doc.setQuality(quality);
        doc.setHitCount(0);
        doc.setEnabled(true);
        doc.setCreatedAt(LocalDateTime.now());
        return doc;
    }
}

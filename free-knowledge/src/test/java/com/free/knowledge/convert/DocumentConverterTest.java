package com.free.knowledge.convert;

import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqDocumentVersion;
import com.free.knowledge.model.vo.ChunkVO;
import com.free.knowledge.model.vo.DocumentDetailVO;
import com.free.knowledge.model.vo.DocumentVO;
import com.free.knowledge.model.vo.ImportResultVO;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentConverterTest {

    private final DocumentConverter converter = Mappers.getMapper(DocumentConverter.class);

    @Test
    void listItemFallsBackToZeroWhenVersionMissing() {
        RqDocument document = new RqDocument();
        document.setId(11L);
        document.setCode("DOC-11");
        document.setTitle("需求文档");
        document.setCurrentVersion(3);
        document.setCreatedAt(LocalDateTime.of(2026, 1, 2, 3, 4, 5));
        document.setUpdatedAt(LocalDateTime.of(2026, 1, 3, 3, 4, 5));

        DocumentVO vo = converter.toVO(document, null);

        assertThat(vo.getId()).isEqualTo(11L);
        assertThat(vo.getCode()).isEqualTo("DOC-11");
        assertThat(vo.getCurrentVersion()).isEqualTo(3);
        assertThat(vo.getTags()).isEmpty();
        assertThat(vo.getChunkCount()).isZero();
        assertThat(vo.getCharCount()).isZero();
        assertThat(vo.getIngestStatus()).isNull();
        assertThat(vo.getErrorMessage()).isNull();
        assertThat(vo.getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 1, 2, 3, 4, 5));
    }

    @Test
    void listItemTakesDerivedFieldsFromCurrentVersion() {
        RqDocument document = new RqDocument();
        document.setId(12L);
        RqDocumentVersion version = new RqDocumentVersion();
        version.setChunkCount(8);
        version.setCharCount(1200);
        version.setIngestStatus("chunked");
        version.setErrorMessage("上次失败");

        DocumentVO vo = converter.toVO(document, version);

        assertThat(vo.getChunkCount()).isEqualTo(8);
        assertThat(vo.getCharCount()).isEqualTo(1200);
        assertThat(vo.getIngestStatus()).isEqualTo("chunked");
        assertThat(vo.getErrorMessage()).isEqualTo("上次失败");
    }

    @Test
    void detailNestsCurrentVersionAndLeavesCollectionsToService() {
        RqDocument document = new RqDocument();
        document.setId(13L);
        document.setTitle("详情");
        RqDocumentVersion version = new RqDocumentVersion();
        version.setDocumentId(13L);
        version.setVersion(2);
        version.setCharCount(500);

        DocumentDetailVO vo = converter.toDetailVO(document, version);

        assertThat(vo.getCurrentVersion()).isNotNull();
        assertThat(vo.getCurrentVersion().getDocumentId()).isEqualTo(13L);
        assertThat(vo.getCurrentVersion().getVersion()).isEqualTo(2);
        assertThat(vo.getCurrentVersion().getCharCount()).isEqualTo(500);
        assertThat(vo.getTags()).isEmpty();
        assertThat(vo.getVersions()).isNull();
        assertThat(vo.getChunks()).isNull();
        assertThat(vo.getPageLinks()).isNull();
        assertThat(vo.getMetricLinks()).isNull();
    }

    @Test
    void chunkPreviewTruncatesAtFiveHundredChars() {
        RqChunk chunk = new RqChunk();
        chunk.setChunkNo(1);
        chunk.setText("a".repeat(600));
        chunk.setMetricCodes(null);
        chunk.setEmbeddingStatus("none");

        ChunkVO preview = converter.toChunkVO(chunk, true);
        assertThat(preview.getTruncated()).isTrue();
        assertThat(preview.getText()).hasSize(501).endsWith("…");
        assertThat(preview.getMetricCodes()).isEmpty();
        assertThat(preview.getEmbeddingStatus()).isEqualTo("skipped");

        ChunkVO full = converter.toChunkVO(chunk, false);
        assertThat(full.getTruncated()).isFalse();
        assertThat(full.getText()).hasSize(600);
    }

    @Test
    void nullTextBecomesEmpty() {
        RqChunk chunk = new RqChunk();
        chunk.setText(null);

        ChunkVO vo = converter.toChunkVO(chunk, true);

        assertThat(vo.getText()).isEmpty();
        assertThat(vo.getTruncated()).isFalse();
    }

    @Test
    void importResultKeepsCodeFromDocumentAndCountsFromVersion() {
        RqDocument document = new RqDocument();
        document.setCode("DOC-14");
        RqDocumentVersion version = new RqDocumentVersion();
        version.setDocumentId(14L);
        version.setVersion(1);
        version.setCharCount(300);
        version.setHeadingCount(4);
        version.setChunkCount(2);
        version.setIngestStatus("chunked");

        ImportResultVO vo = converter.toImportResult(document, version);

        assertThat(vo.getDocumentId()).isEqualTo(14L);
        assertThat(vo.getCode()).isEqualTo("DOC-14");
        assertThat(vo.getVersion()).isEqualTo(1);
        assertThat(vo.getCharCount()).isEqualTo(300);
        assertThat(vo.getHeadingCount()).isEqualTo(4);
        assertThat(vo.getChunkCount()).isEqualTo(2);
        assertThat(vo.getIngestStatus()).isEqualTo("chunked");
    }

    @Test
    void tagsAreKeptWhenPresent() {
        RqDocument document = new RqDocument();
        document.setTags(List.of("需求", "指标"));

        DocumentVO vo = converter.toVO(document, null);

        assertThat(vo.getTags()).containsExactly("需求", "指标");
    }

    @Test
    void sourceTrackingFieldsAreMapped() {
        RqDocument document = new RqDocument();
        document.setSourceType("confluence");
        document.setSourceRef("123456");
        document.setSourceSpace("ENG");
        document.setSourceVersion("7");

        DocumentVO list = converter.toVO(document, null);
        DocumentDetailVO detail = converter.toDetailVO(document, null);

        assertThat(list.getSourceType()).isEqualTo("confluence");
        assertThat(list.getSourceRef()).isEqualTo("123456");
        assertThat(list.getSourceSpace()).isEqualTo("ENG");
        assertThat(list.getSourceVersion()).isEqualTo("7");
        assertThat(detail.getSourceType()).isEqualTo("confluence");
        assertThat(detail.getSourceRef()).isEqualTo("123456");
    }

    @Test
    void importResultCarriesSourceFieldsAndLeavesUnchangedToService() {
        RqDocument document = new RqDocument();
        document.setSourceType("upload");
        document.setSourceRef("需求.pdf");
        document.setSourceVersion("abcd1234");
        RqDocumentVersion version = new RqDocumentVersion();
        version.setVersion(1);

        ImportResultVO vo = converter.toImportResult(document, version);

        assertThat(vo.getSourceType()).isEqualTo("upload");
        assertThat(vo.getSourceRef()).isEqualTo("需求.pdf");
        assertThat(vo.getSourceVersion()).isEqualTo("abcd1234");
        assertThat(vo.getUnchanged()).isNull();
    }
}

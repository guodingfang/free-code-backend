package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.yuque.YuqueClient;
import com.free.knowledge.client.yuque.YuqueMarkdownNormalizer;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.dto.YuqueImportDTO;
import com.free.knowledge.model.dto.YuqueSyncDTO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;
import com.free.knowledge.model.vo.YuqueSyncResultVO;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.DocumentSourceService;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.support.KnowledgeConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class YuqueSyncServiceTest {

    private static final String NS = "odbrqo/iy538z";
    private static final long BOOK_ID = 44706074L;
    private static final String ROOT = "PadZwS2rag4GaVJw";

    private final YuqueClient yuqueClient = mock(YuqueClient.class);
    private final DocumentService documentService = mock(DocumentService.class);
    private final DocumentSourceService documentSourceService = mock(DocumentSourceService.class);
    private final JobService jobService = mock(JobService.class);
    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> valueOps = mock(ValueOperations.class);
    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final YuqueMarkdownNormalizer normalizer = new YuqueMarkdownNormalizer();

    private YuqueSyncServiceImpl service;

    @BeforeEach
    void setUp() {
        properties.getYuque().setEnabled(true);
        properties.getYuque().setBaseUrl("https://fxcktc.yuque.com");
        properties.getYuque().setCookie("yuque_ctoken=ctk; _yuque_session=sess");
        properties.getYuque().setHostAllowlist(List.of("fxcktc.yuque.com"));
        properties.getYuque().setNamespace(NS);
        properties.getYuque().setBookId(String.valueOf(BOOK_ID));
        properties.getYuque().setTocRootUuid(ROOT);
        properties.getYuque().setRequestIntervalMs(0);
        service = new YuqueSyncServiceImpl(yuqueClient, normalizer, documentService,
                documentSourceService, jobService, properties, redisTemplate);

        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(jobService.begin(anyString(), isNull(), any(), any(), any(), any())).thenReturn(1L);
        // resolveBookId 有无参与带参两个重载：sync 用无参，importOne（docUrl 场景）用带参
        YuqueClient.BookRef bookRef = new YuqueClient.BookRef(BOOK_ID, NS, "config");
        when(yuqueClient.resolveBookId()).thenReturn(bookRef);
        when(yuqueClient.resolveBookId(anyString())).thenReturn(bookRef);
    }

    @Test
    void syncImportsMarkdownDocsAndSkipsNonExportableFormats() {
        givenCatalog(
                node("TITLE", "新能源", ROOT, "", 1),
                node("TITLE", "山西", "u-sx", "", 2),
                node("DOC", "出清结果分析", "u-1", "doc-1", 3),
                node("DOC", "需求管理表", "u-2", "doc-2", 3));
        givenDocs(
                doc("1001", "doc-1", "出清结果分析", "lake", "2026-11-18T03:54:24.000Z"),
                doc("1002", "doc-2", "需求管理表", "laketable", "2026-11-18T03:54:24.000Z"));
        when(yuqueClient.fetchMarkdown(NS, "doc-1"))
                .thenReturn(YuqueClient.MarkdownResult.success(
                        "# <font style=\"color:#000;\">出清结果分析</font>\n\n正文"));
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "1001")).thenReturn(null);
        when(documentSourceService.importYuqueDoc(any(), eq(NS), anyString(), any(), any(),
                any(), anyString(), eq(false), eq(7L), eq("tester")))
                .thenReturn(imported(900L));

        YuqueSyncResultVO result = service.sync(new YuqueSyncDTO(), 7L, "tester");

        assertThat(result.getScanned()).isEqualTo(2);
        // scanned 是「本次处理数」，total 是「子树内总数」：两者在 limit 截断时不同
        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getCreated()).isEqualTo(1);
        assertThat(result.getSkipped()).isEqualTo(1);
        assertThat(result.getFailed()).isZero();
        assertThat(result.getSkips()).singleElement().asString().contains("laketable");
        assertThat(result.getTruncated()).isFalse();
        // 数据表不应该触发正文请求
        verify(yuqueClient, never()).fetchMarkdown(NS, "doc-2");
    }

    @Test
    void syncSkipsBodyFetchWhenContentVersionUnchanged() {
        givenCatalog(
                node("TITLE", "新能源", ROOT, "", 1),
                node("DOC", "某需求", "u-1", "doc-1", 2));
        givenDocs(doc("1001", "doc-1", "某需求", "lake", "2026-11-18T03:54:24.000Z"));
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "1001"))
                .thenReturn(ref(500L, "2026-11-18T03:54:24.000Z", KnowledgeConstants.STATUS_ACTIVE));

        YuqueSyncResultVO result = service.sync(new YuqueSyncDTO(), 7L, "tester");

        assertThat(result.getUnchanged()).isEqualTo(1);
        assertThat(result.getCreated()).isZero();
        verify(yuqueClient, never()).fetchMarkdown(anyString(), anyString());
        verify(documentSourceService, never()).importYuqueDoc(any(), any(), any(), any(), any(),
                any(), any(), any(Boolean.class), any(), any());
    }

    @Test
    void syncReactivatesArchivedDocumentWhoseVersionIsUnchanged() {
        givenCatalog(
                node("TITLE", "新能源", ROOT, "", 1),
                node("DOC", "某需求", "u-1", "doc-1", 2));
        givenDocs(doc("1001", "doc-1", "某需求", "lake", "v9"));
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "1001"))
                .thenReturn(ref(500L, "v9", KnowledgeConstants.STATUS_ARCHIVED));

        service.sync(new YuqueSyncDTO(), 7L, "tester");

        verify(documentService).reactivate(500L);
    }

    @Test
    void syncArchivesMissingOnlyOnCompleteRun() {
        givenCatalog(
                node("TITLE", "新能源", ROOT, "", 1),
                node("DOC", "某需求", "u-1", "doc-1", 2));
        givenDocs(doc("1001", "doc-1", "某需求", "lake", "v1"));
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "1001")).thenReturn(null);
        when(yuqueClient.fetchMarkdown(NS, "doc-1"))
                .thenReturn(YuqueClient.MarkdownResult.success("# 正文"));
        when(documentSourceService.importYuqueDoc(any(), any(), any(), any(), any(), any(),
                any(), eq(false), any(), any())).thenReturn(imported(900L));
        when(documentService.archiveDocumentsExcept(eq(KnowledgeConstants.SOURCE_YUQUE), eq(NS), any()))
                .thenReturn(3);

        YuqueSyncDTO dto = new YuqueSyncDTO();
        dto.setArchiveMissing(true);

        YuqueSyncResultVO result = service.sync(dto, 7L, "tester");

        assertThat(result.getArchived()).isEqualTo(3);
    }

    @Test
    void syncDoesNotArchiveWhenAnyDocumentFailed() {
        givenCatalog(
                node("TITLE", "新能源", ROOT, "", 1),
                node("DOC", "会失败的", "u-1", "doc-1", 2));
        givenDocs(doc("1001", "doc-1", "会失败的", "lake", "v1"));
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "1001")).thenReturn(null);
        when(yuqueClient.fetchMarkdown(NS, "doc-1"))
                .thenReturn(YuqueClient.MarkdownResult.failure(500, "语雀返回 500"));

        YuqueSyncDTO dto = new YuqueSyncDTO();
        dto.setArchiveMissing(true);

        YuqueSyncResultVO result = service.sync(dto, 7L, "tester");

        assertThat(result.getFailed()).isEqualTo(1);
        assertThat(result.getArchived()).isZero();
        verify(documentService, never()).archiveDocumentsExcept(any(), any(), any());
    }

    @Test
    void syncDoesNotArchiveWhenTruncated() {
        givenCatalog(
                node("TITLE", "新能源", ROOT, "", 1),
                node("DOC", "需求一", "u-1", "doc-1", 2),
                node("DOC", "需求二", "u-2", "doc-2", 2));
        givenDocs(
                doc("1001", "doc-1", "需求一", "lake", "v1"),
                doc("1002", "doc-2", "需求二", "lake", "v1"));
        when(documentService.findSource(anyString(), anyString())).thenReturn(null);
        when(yuqueClient.fetchMarkdown(anyString(), anyString()))
                .thenReturn(YuqueClient.MarkdownResult.success("# 正文"));
        when(documentSourceService.importYuqueDoc(any(), any(), any(), any(), any(), any(),
                any(), eq(false), any(), any())).thenReturn(imported(900L));

        YuqueSyncDTO dto = new YuqueSyncDTO();
        dto.setLimit(1);
        dto.setArchiveMissing(true);

        YuqueSyncResultVO result = service.sync(dto, 7L, "tester");

        assertThat(result.getTruncated()).isTrue();
        assertThat(result.getNextStart()).isEqualTo(1);
        // 本次只处理 1 篇，但子树共 2 篇：前端应展示「1 / 2」
        assertThat(result.getScanned()).isEqualTo(1);
        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getArchived()).isZero();
        verify(documentService, never()).archiveDocumentsExcept(any(), any(), any());
    }

    @Test
    void syncRejectsWhenAnotherSyncHoldsTheLock() {
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        assertThatThrownBy(() -> service.sync(new YuqueSyncDTO(), 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.CONFLICT.getCode()));
    }

    @Test
    void syncRejectsLimitAboveConfiguredMax() {
        properties.getYuque().setMaxDocsPerSync(10);
        YuqueSyncDTO dto = new YuqueSyncDTO();
        dto.setLimit(11);

        assertThatThrownBy(() -> service.sync(dto, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode()));
    }

    @Test
    void syncFailsJobWhenCatalogFetchFails() {
        when(yuqueClient.listCatalog(BOOK_ID))
                .thenThrow(new BusinessException(ResultCode.YUQUE_UNAVAILABLE, "Cookie 可能已过期"));

        assertThatThrownBy(() -> service.sync(new YuqueSyncDTO(), 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.YUQUE_UNAVAILABLE.getCode()));
        verify(jobService).fail(eq(1L), anyString(), anyString(), anyLong());
    }

    @Test
    void syncSkipsDocumentThatHasNoMarkdownBody() {
        givenCatalog(
                node("TITLE", "新能源", ROOT, "", 1),
                node("DOC", "只有图", "u-1", "doc-1", 2));
        givenDocs(doc("1001", "doc-1", "只有图", "lake", "v1"));
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "1001")).thenReturn(null);
        when(yuqueClient.fetchMarkdown(NS, "doc-1")).thenReturn(
                YuqueClient.MarkdownResult.success("![画板](https://cdn.example.com/a.png)"));

        YuqueSyncResultVO result = service.sync(new YuqueSyncDTO(), 7L, "tester");

        assertThat(result.getSkipped()).isEqualTo(1);
        assertThat(result.getSkips()).singleElement().asString().contains("正文为空");
    }

    @Test
    void syncTreatsEmptyUpstreamBodyAsSkipNotFailure() {
        // 真实联调发现：语雀对纯画板 / 空文档返回 200 + 空正文。
        // 这属于能力边界，算 failed 会让每轮同步出现固定失败数并永久阻断 archiveMissing。
        givenCatalog(
                node("TITLE", "新能源", ROOT, "", 1),
                node("DOC", "空文档", "u-1", "doc-1", 2));
        givenDocs(doc("1001", "doc-1", "空文档", "lake", "v1"));
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "1001")).thenReturn(null);
        when(yuqueClient.fetchMarkdown(NS, "doc-1")).thenReturn(
                YuqueClient.MarkdownResult.emptyBody("语雀文档正文为空（纯画板或未填写内容）"));

        YuqueSyncDTO dto = new YuqueSyncDTO();
        dto.setArchiveMissing(true);

        YuqueSyncResultVO result = service.sync(dto, 7L, "tester");

        assertThat(result.getSkipped()).isEqualTo(1);
        assertThat(result.getFailed()).isZero();
        assertThat(result.getSkips()).singleElement().asString().contains("正文为空");
        // 没有真实失败，完整同步才允许归档
        verify(documentService).archiveDocumentsExcept(eq(KnowledgeConstants.SOURCE_YUQUE), eq(NS), any());
    }

    @Test
    void importOneRejectsEmptyBodyWithActionableMessage() {
        when(yuqueClient.resolveBookId(anyString())).thenReturn(new YuqueClient.BookRef(BOOK_ID, NS, "config"));
        when(yuqueClient.listDocs(BOOK_ID)).thenReturn(List.of(
                doc("1001", "doc-1", "空文档", "lake", "v1")));
        when(yuqueClient.fetchMarkdown(NS, "doc-1")).thenReturn(
                YuqueClient.MarkdownResult.emptyBody("语雀文档正文为空（纯画板或未填写内容）"));

        YuqueImportDTO dto = new YuqueImportDTO();
        dto.setSlug("doc-1");

        assertThatThrownBy(() -> service.importOne(dto, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode());
                    assertThat(e.getMessage()).contains("没有可导出的正文");
                });
        verify(documentSourceService, never()).importYuqueDoc(any(), any(), any(), any(), any(),
                any(), any(), any(Boolean.class), any(), any());
    }

    @Test
    void importOneRejectsNonExportableFormatExplicitly() {
        when(yuqueClient.resolveBookId(anyString())).thenReturn(new YuqueClient.BookRef(BOOK_ID, NS, "config"));
        when(yuqueClient.listDocs(BOOK_ID)).thenReturn(List.of(
                doc("1002", "tbl", "需求管理表", "laketable", "v1")));

        YuqueImportDTO dto = new YuqueImportDTO();
        dto.setSlug("tbl");

        assertThatThrownBy(() -> service.importOne(dto, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode());
                    assertThat(e.getMessage()).contains("laketable");
                });
    }

    @Test
    void importOneReportsNotFoundForUnknownSlug() {
        when(yuqueClient.resolveBookId(anyString())).thenReturn(new YuqueClient.BookRef(BOOK_ID, NS, "config"));
        when(yuqueClient.listDocs(BOOK_ID)).thenReturn(List.of());

        YuqueImportDTO dto = new YuqueImportDTO();
        dto.setSlug("nope");

        assertThatThrownBy(() -> service.importOne(dto, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.NOT_FOUND.getCode()));
    }

    @Test
    void importOneRequiresSlugOrDocId() {
        YuqueImportDTO dto = new YuqueImportDTO();
        dto.setNamespace(NS);

        assertThatThrownBy(() -> service.importOne(dto, 7L, "tester"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode()));
    }

    @Test
    void syncInfersProvinceTagAndDocType() {
        givenCatalog(
                node("TITLE", "新能源", ROOT, "", 1),
                node("TITLE", "山西", "u-sx", "", 2),
                node("TITLE", "需求规格说明书", "u-spec", "", 3),
                node("DOC", "山西2.4", "u-1", "doc-1", 4));
        givenDocs(doc("1001", "doc-1", "山西电力交易支持系统（新能源）需求规格说明书2.4",
                "lake", "v1"));
        when(documentService.findSource(KnowledgeConstants.SOURCE_YUQUE, "1001")).thenReturn(null);
        when(yuqueClient.fetchMarkdown(NS, "doc-1"))
                .thenReturn(YuqueClient.MarkdownResult.success("# 正文"));
        when(documentSourceService.importYuqueDoc(any(), any(), any(), any(),
                eq("requirement"), any(), any(), eq(false), any(), any()))
                .thenReturn(imported(900L));

        YuqueSyncResultVO result = service.sync(new YuqueSyncDTO(), 7L, "tester");

        assertThat(result.getCreated()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 子树取值

    @Test
    void subtreeRestrictsToRootDescendants() {
        List<YuqueClient.CatalogNode> catalog = List.of(
                node("TITLE", "售电", "other-root", "", 1),
                node("DOC", "售电需求", "d-other", "doc-x", 2),
                node("TITLE", "新能源", ROOT, "", 1),
                node("TITLE", "山西", "u-sx", "", 2),
                node("DOC", "出清结果分析", "u-1", "doc-1", 3),
                node("DOC", "中长期", "u-2", "doc-2", 3),
                node("TITLE", "月度复盘", "next-root", "", 1));

        YuqueSyncServiceImpl.Subtree subtree = YuqueSyncServiceImpl.Subtree.of(catalog, ROOT);

        assertThat(subtree.documents()).extracting(YuqueClient.CatalogNode::slug)
                .containsExactly("doc-1", "doc-2");
        assertThat(subtree.ancestorsOf("u-1")).containsExactly("新能源", "山西");
    }

    @Test
    void subtreeWithoutRootCoversWholeBook() {
        List<YuqueClient.CatalogNode> catalog = List.of(
                node("TITLE", "新能源", ROOT, "", 1),
                node("DOC", "一", "u-1", "doc-1", 2),
                node("DOC", "二", "u-2", "doc-2", 1));

        YuqueSyncServiceImpl.Subtree subtree = YuqueSyncServiceImpl.Subtree.of(catalog, "");

        assertThat(subtree.documents()).hasSize(2);
        assertThat(subtree.ancestorsOf("u-2")).isEmpty();
    }

    @Test
    void subtreeWithUnknownRootYieldsNoDocuments() {
        YuqueSyncServiceImpl.Subtree subtree = YuqueSyncServiceImpl.Subtree.of(
                List.of(node("DOC", "一", "u-1", "doc-1", 1)), "missing");

        assertThat(subtree.documents()).isEmpty();
    }

    // ---------------------------------------------------------------- docType 推断

    @Test
    void inferDocTypePrefersRequirementOverDesign() {
        assertThat(YuqueSyncServiceImpl.inferDocType("山西需求规格说明书2.4", List.of()))
                .isEqualTo("requirement");
        assertThat(YuqueSyncServiceImpl.inferDocType("模拟仿真系统产品设计方案V1.5", List.of()))
                .isEqualTo("design");
        assertThat(YuqueSyncServiceImpl.inferDocType("各省发电侧新能源计算公式", List.of()))
                .isEqualTo("metric");
        assertThat(YuqueSyncServiceImpl.inferDocType("会议室白板", List.of()))
                .isEqualTo("other");
        // 目录层级也参与判断
        assertThat(YuqueSyncServiceImpl.inferDocType("V1.0", List.of("需求规格说明书")))
                .isEqualTo("requirement");
    }

    // ---------------------------------------------------------------- helpers

    private void givenCatalog(YuqueClient.CatalogNode... nodes) {
        when(yuqueClient.listCatalog(BOOK_ID)).thenReturn(new ArrayList<>(List.of(nodes)));
    }

    private void givenDocs(YuqueClient.DocSummary... docs) {
        when(yuqueClient.listDocs(BOOK_ID)).thenReturn(new ArrayList<>(List.of(docs)));
    }

    private static YuqueClient.CatalogNode node(String type, String title, String uuid,
                                                String slug, int level) {
        return new YuqueClient.CatalogNode(type, title, uuid, slug, level);
    }

    private static YuqueClient.DocSummary doc(String docId, String slug, String title,
                                              String format, String updatedAt) {
        return new YuqueClient.DocSummary(docId, slug, title, format, 100, updatedAt);
    }

    private static SourceDocumentRef ref(Long id, String version, String status) {
        return new SourceDocumentRef(id, "DOC-" + id, "标题", KnowledgeConstants.SOURCE_YUQUE,
                "1001", NS, version, 1, status);
    }

    private static ImportResultVO imported(Long documentId) {
        ImportResultVO vo = new ImportResultVO();
        vo.setDocumentId(documentId);
        vo.setUnchanged(false);
        return vo;
    }
}

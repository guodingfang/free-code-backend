package com.free.knowledge.client.yuque;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.config.KnowledgeProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class YuqueClientTest {

    private static final String BASE = "https://fxcktc.yuque.com";
    private static final String COOKIE = "yuque_ctoken=ctk-123; _yuque_session=sess-abc";

    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final KnowledgeProperties properties = new KnowledgeProperties();

    private MockRestServiceServer server;
    private YuqueClient client;

    @BeforeEach
    void setUp() {
        server = MockRestServiceServer.bindTo(restTemplate).build();
        properties.getYuque().setEnabled(true);
        properties.getYuque().setBaseUrl(BASE + "/");
        properties.getYuque().setCookie(COOKIE);
        properties.getYuque().setHostAllowlist(List.of("fxcktc.yuque.com"));
        properties.getYuque().setNamespace("odbrqo/iy538z");
        properties.getYuque().setMaxDocChars(1_000);
        client = new YuqueClient(restTemplate, objectMapper, properties);
    }

    @Test
    void requireConfiguredValidatesAllSecurityInputs() {
        assertBusinessError(clientWith(y -> y.setEnabled(false))::requireConfigured, "未启用");
        assertBusinessError(clientWith(y -> y.setCookie(""))::requireConfigured, "未配置 cookie");
        assertBusinessError(clientWith(y -> y.setHostAllowlist(List.of()))::requireConfigured,
                "host-allowlist");
        assertBusinessError(clientWith(y -> y.setHostAllowlist(List.of("other.example.com")))
                ::requireConfigured, "不在白名单");

        client.requireConfigured();
    }

    @Test
    void statusNeverLeaksCookie() {
        YuqueClient.YuqueStatus status = client.status();
        assertThat(status.configured()).isTrue();
        assertThat(status.baseUrlHost()).isEqualTo("fxcktc.yuque.com");
        assertThat(status.toString()).doesNotContain("sess-abc").doesNotContain("ctk-123");
    }

    @Test
    void resolveBookIdPrefersConfiguredValue() {
        properties.getYuque().setBookId("44706074");

        YuqueClient.BookRef book = client.resolveBookId();

        assertThat(book.bookId()).isEqualTo(44706074L);
        assertThat(book.source()).isEqualTo("config");
        // 配置命中时不应发起任何上游请求
        server.verify();
    }

    @Test
    void resolveBookIdRejectsNonNumericConfiguredValue() {
        properties.getYuque().setBookId("not-a-number");

        assertBusinessError(client::resolveBookId, "book-id");
    }

    @Test
    void resolveBookIdFromUserBooks() {
        server.expect(requestTo(BASE + "/api/mine/user_books?user_type=Group"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Cookie", COOKIE))
                .andRespond(withSuccess("""
                        {"data":[{"id":44706074,"slug":"iy538z","namespace":"odbrqo/iy538z",
                        "name":"产品设计"}]}
                        """, MediaType.APPLICATION_JSON));

        YuqueClient.BookRef book = client.resolveBookId();

        assertThat(book.bookId()).isEqualTo(44706074L);
        assertThat(book.source()).isEqualTo("user_books");
    }

    @Test
    void resolveBookIdFallsBackToBookPageHtml() {
        // 跨团队库不在「我的团队库」里，只能从书籍页内嵌的 URL 编码 JSON 取 id
        server.expect(requestTo(BASE + "/api/mine/user_books?user_type=Group"))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/api/mine/user_books?user_type=User"))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/odbrqo/iy538z"))
                .andRespond(withSuccess(
                        "<html>...%22book%22%3A%7B%22id%22%3A44706074%2C%22slug%22...</html>",
                        MediaType.TEXT_HTML));

        YuqueClient.BookRef book = client.resolveBookId();

        assertThat(book.bookId()).isEqualTo(44706074L);
        assertThat(book.source()).isEqualTo("book_page");
    }

    @Test
    void resolveBookIdReportsActionableErrorWhenAllStrategiesFail() {
        server.expect(requestTo(BASE + "/api/mine/user_books?user_type=Group"))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/api/mine/user_books?user_type=User"))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/odbrqo/iy538z"))
                .andRespond(withSuccess("<html>no id here</html>", MediaType.TEXT_HTML));

        assertThatThrownBy(client::resolveBookId)
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ResultCode.YUQUE_UNAVAILABLE.getCode());
                    assertThat(e.getMessage()).contains("book-id");
                });
    }

    @Test
    void expiresCookieMapsToUnavailableNotUpstream() {
        server.expect(requestTo(BASE + "/api/catalog_nodes?book_id=1"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> client.listCatalog(1L))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ResultCode.YUQUE_UNAVAILABLE.getCode());
                    assertThat(e.getMessage()).contains("Cookie");
                    // 错误文案里不能出现 Cookie 值
                    assertThat(e.getMessage()).doesNotContain("sess-abc");
                });
    }

    @Test
    void loginPageReturnedAsHtmlIsReportedAsUpstreamError() {
        server.expect(requestTo(BASE + "/api/docs?book_id=1"))
                .andRespond(withSuccess("<html>login</html>", MediaType.TEXT_HTML));

        assertThatThrownBy(() -> client.listDocs(1L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.YUQUE_UPSTREAM.getCode()));
    }

    @Test
    void listCatalogParsesFlatNodesWithLevels() {
        server.expect(requestTo(BASE + "/api/catalog_nodes?book_id=44706074"))
                .andExpect(header("X-CSRF-TOKEN", "ctk-123"))
                .andRespond(withSuccess("""
                        {"data":[
                          {"type":"TITLE","title":"新能源","uuid":"PadZwS2rag4GaVJw","level":1},
                          {"type":"TITLE","title":"山西","uuid":"u2","level":2},
                          {"type":"DOC","title":"出清结果分析","uuid":"u3","url":"spr1khrsrmwflaed","level":3},
                          {"type":"LINK","title":"需求池","uuid":"u4","level":3}
                        ]}
                        """, MediaType.APPLICATION_JSON));

        List<YuqueClient.CatalogNode> nodes = client.listCatalog(44706074L);

        assertThat(nodes).hasSize(4);
        assertThat(nodes.get(0).isTitle()).isTrue();
        assertThat(nodes.get(2).isDocument()).isTrue();
        assertThat(nodes.get(2).slug()).isEqualTo("spr1khrsrmwflaed");
        assertThat(nodes.get(3).isDocument()).isFalse();
    }

    @Test
    void listDocsParsesMetadataAndFormat() {
        server.expect(requestTo(BASE + "/api/docs?book_id=44706074"))
                .andRespond(withSuccess("""
                        {"data":[
                          {"id":290819782,"slug":"sww3nv57yy6c9fdx","title":"261105风陵渡需求",
                           "format":"lake","word_count":2831,
                           "content_updated_at":"2026-11-18T03:54:24.000Z"},
                          {"id":291,"slug":"tbl1","title":"需求管理","format":"laketable",
                           "word_count":0,"content_updated_at":null}
                        ]}
                        """, MediaType.APPLICATION_JSON));

        List<YuqueClient.DocSummary> docs = client.listDocs(44706074L);

        assertThat(docs).hasSize(2);
        assertThat(docs.get(0).docId()).isEqualTo("290819782");
        assertThat(docs.get(0).isMarkdownExportable()).isTrue();
        assertThat(docs.get(0).contentUpdatedAt()).isEqualTo("2026-11-18T03:54:24.000Z");
        assertThat(docs.get(1).isMarkdownExportable()).isFalse();
    }

    @Test
    void fetchMarkdownReturnsBody() {
        server.expect(requestTo(BASE + "/odbrqo/iy538z/sww3nv57yy6c9fdx/markdown"
                        + "?attachment=true&latexcode=false&anchor=false&linebreak=false"))
                .andRespond(withSuccess("# 标题\n\n正文",
                        MediaType.valueOf("text/plain;charset=UTF-8")));

        YuqueClient.MarkdownResult result =
                client.fetchMarkdown("odbrqo/iy538z", "sww3nv57yy6c9fdx");

        assertThat(result.success()).isTrue();
        assertThat(result.markdown()).contains("# 标题");
    }

    @Test
    void fetchMarkdownTreats404AsNotMarkdown() {
        server.expect(requestTo(BASE + "/odbrqo/iy538z/tbl1/markdown"
                        + "?attachment=true&latexcode=false&anchor=false&linebreak=false"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.NOT_FOUND));

        YuqueClient.MarkdownResult result = client.fetchMarkdown("odbrqo/iy538z", "tbl1");

        assertThat(result.success()).isFalse();
        assertThat(result.notMarkdown()).isTrue();
        assertThat(result.emptyContent()).isFalse();
        assertThat(result.error()).contains("无法导出 Markdown");
    }

    @Test
    void fetchMarkdownTreatsEmpty200BodyAsEmptyContentNotFailure() {
        // 真实联调发现：纯画板 / 空文档返回 200 + 空正文。
        // 必须与「上游故障」区分，否则同步会把它算成失败并阻断归档。
        server.expect(requestTo(BASE + "/odbrqo/iy538z/empty1/markdown"
                        + "?attachment=true&latexcode=false&anchor=false&linebreak=false"))
                .andRespond(withSuccess("", MediaType.valueOf("text/markdown;charset=UTF-8")));

        YuqueClient.MarkdownResult result = client.fetchMarkdown("odbrqo/iy538z", "empty1");

        assertThat(result.success()).isFalse();
        assertThat(result.emptyContent()).isTrue();
        assertThat(result.notMarkdown()).isFalse();
        assertThat(result.error()).contains("正文为空");
    }

    @Test
    void fetchMarkdownTreatsWhitespaceOnlyBodyAsEmptyContent() {
        server.expect(requestTo(BASE + "/odbrqo/iy538z/empty2/markdown"
                        + "?attachment=true&latexcode=false&anchor=false&linebreak=false"))
                .andRespond(withSuccess("\n\n", MediaType.valueOf("text/markdown;charset=UTF-8")));

        YuqueClient.MarkdownResult result = client.fetchMarkdown("odbrqo/iy538z", "empty2");

        assertThat(result.emptyContent()).isTrue();
    }

    @Test
    void fetchMarkdownRejectsOversizeBody() {
        server.expect(requestTo(BASE + "/odbrqo/iy538z/big/markdown"
                        + "?attachment=true&latexcode=false&anchor=false&linebreak=false"))
                .andRespond(withSuccess("x".repeat(1_001), MediaType.TEXT_PLAIN));

        YuqueClient.MarkdownResult result = client.fetchMarkdown("odbrqo/iy538z", "big");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("超过上限");
    }

    @Test
    void fetchMarkdownRejectsInvalidSlugWithoutNetwork() {
        assertThatThrownBy(() -> client.fetchMarkdown("odbrqo/iy538z", "bad slug!"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode()));
        assertThatThrownBy(() -> client.fetchMarkdown("bad", "abc"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode()));
        server.verify();
    }

    @Test
    void parseDocUrlExtractsNamespaceAndSlug() {
        YuqueClient.DocUrl parsed = client.parseDocUrl(
                "https://fxcktc.yuque.com/odbrqo/iy538z/gc9umih69mwpdraz");
        assertThat(parsed.namespace()).isEqualTo("odbrqo/iy538z");
        assertThat(parsed.slug()).isEqualTo("gc9umih69mwpdraz");

        // 带查询串与锚点、带尾部斜杠
        assertThat(client.parseDocUrl("https://fxcktc.yuque.com/odbrqo/iy538z/abc?x=1#sec")
                .slug()).isEqualTo("abc");
        assertThat(client.parseDocUrl("https://fxcktc.yuque.com/odbrqo/iy538z/abc/")
                .slug()).isEqualTo("abc");
        // 子路径前缀（语雀有时带 /dashboard 之类）不作为三段解析依据，取前三段
        assertThat(client.parseDocUrl("https://FX CKTC.yuque.com/odbrqo/iy538z/abc".replace(" ", ""))
                .namespace()).isEqualTo("odbrqo/iy538z");
    }

    @Test
    void parseDocUrlRejectsForeignHost() {
        assertThatThrownBy(() -> client.parseDocUrl("https://evil.example.com/odbrqo/iy538z/abc"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode());
                    assertThat(e.getMessage()).contains("不在语雀白名单");
                    assertThat(e.getMessage()).contains("evil.example.com");
                });
    }

    @Test
    void parseDocUrlRejectsMalformedInput() {
        assertBusinessError0(() -> client.parseDocUrl("not-a-url"), "http(s)");
        assertBusinessError0(() -> client.parseDocUrl("https://fxcktc.yuque.com/onlyone"), "格式");
        assertBusinessError0(() -> client.parseDocUrl("ftp://fxcktc.yuque.com/a/b/c"), "http(s)");
        assertBusinessError0(() -> client.parseDocUrl(null), "不能为空");
    }

    @Test
    void resolveBookIdWithExplicitNamespaceIgnoresConfiguredBookId() {
        // 显式配置的 book-id 只对配置的 namespace 生效，
        // 否则 docUrl 指向别的库时会被错误地解析成同一个 bookId
        properties.getYuque().setBookId("44706074");
        properties.getYuque().setNamespace("odbrqo/iy538z");

        server.expect(requestTo(BASE + "/api/mine/user_books?user_type=Group"))
                .andRespond(withSuccess("""
                        {"data":[{"id":999,"slug":"other","namespace":"odbrqo/other"}]}
                        """, MediaType.APPLICATION_JSON));

        YuqueClient.BookRef book = client.resolveBookId("odbrqo/other");

        assertThat(book.bookId()).isEqualTo(999L);
        assertThat(book.source()).isEqualTo("user_books");
    }

    @Test
    void listDocsReportsTimeoutAsUpstreamError() {        server.expect(requestTo(BASE + "/api/docs?book_id=9"))
                .andRespond(request -> {
                    throw new java.io.IOException("timeout");
                });

        assertThatThrownBy(() -> client.listDocs(9L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ResultCode.YUQUE_UPSTREAM.getCode()));
    }

    // ---------------------------------------------------------------- helpers

    private YuqueClient clientWith(java.util.function.Consumer<KnowledgeProperties.Yuque> customizer) {
        KnowledgeProperties copy = new KnowledgeProperties();
        copy.getYuque().setEnabled(true);
        copy.getYuque().setBaseUrl(BASE);
        copy.getYuque().setCookie(COOKIE);
        copy.getYuque().setHostAllowlist(List.of("fxcktc.yuque.com"));
        copy.getYuque().setNamespace("odbrqo/iy538z");
        customizer.accept(copy.getYuque());
        return new YuqueClient(restTemplate, objectMapper, copy);
    }

    private void assertBusinessError(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
                                     String expectedFragment) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.getCode()).isEqualTo(ResultCode.YUQUE_UNAVAILABLE.getCode());
            assertThat(e.getMessage()).contains(expectedFragment);
        });
    }

    /** 断言参数校验失败（1001），message 含指定片段 */
    private void assertBusinessError0(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
                                      String expectedFragment) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode());
            assertThat(e.getMessage()).contains(expectedFragment);
        });
    }
}

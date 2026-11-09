package com.free.knowledge.client.confluence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.confluence.ConfluenceClient.ConfluencePage;
import com.free.knowledge.client.confluence.ConfluenceClient.PageFetchResult;
import com.free.knowledge.client.confluence.ConfluenceClient.PageListResult;
import com.free.knowledge.config.KnowledgeProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ConfluenceClientTest {

    private static final String BASE = "https://confluence.example.com";
    private static final String PAGE_URL = BASE
            + "/rest/api/content/123?expand=body.storage,version,space&status=current";
    private static final String LIST_URL = BASE
            + "/rest/api/content?spaceKey=ENG&type=page&status=current&limit=50&start=0&expand=version,space";

    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final KnowledgeProperties properties = new KnowledgeProperties();

    private MockRestServiceServer server;
    private ConfluenceClient client;

    @BeforeEach
    void setUp() {
        server = MockRestServiceServer.bindTo(restTemplate).build();
        properties.getConfluence().setEnabled(true);
        properties.getConfluence().setBaseUrl(BASE + "/");
        properties.getConfluence().setToken("token-abc");
        properties.getConfluence().setHostAllowlist(List.of("confluence.example.com"));
        client = new ConfluenceClient(restTemplate, objectMapper, properties);
    }

    @Test
    void requireConfiguredValidatesAllSecurityInputs() {
        ConfluenceClient disabled = clientWith(c -> c.setEnabled(false));
        assertBusinessError(disabled::requireConfigured, "未启用");

        ConfluenceClient noToken = clientWith(c -> c.setToken(""));
        assertBusinessError(noToken::requireConfigured, "未配置 token");

        ConfluenceClient noAllowlist = clientWith(c -> c.setHostAllowlist(List.of()));
        assertBusinessError(noAllowlist::requireConfigured, "host-allowlist");

        ConfluenceClient wrongHost = clientWith(c -> c.setHostAllowlist(List.of("other.example.com")));
        assertBusinessError(wrongHost::requireConfigured, "不在白名单");

        client.requireConfigured();
    }

    @Test
    void extractPageIdFromUrlAndQuery() {
        assertThat(client.extractPageId("https://confluence.example.com/pages/123456/Requirement"))
                .isEqualTo("123456");
        assertThat(client.extractPageId("https://confluence.example.com/display/ENG?pageId=777"))
                .isEqualTo("777");
    }

    @Test
    void extractPageIdRejectsUnsafeUrls() {
        assertBusinessError(() -> client.extractPageId("https://evil.example.com/pages/1/x"), "白名单");
        assertBusinessError(() -> client.extractPageId("https://user:pass@confluence.example.com/pages/1"),
                "http(s)");
        assertBusinessError(() -> client.extractPageId("javascript:alert(1)"), "http(s)");
        assertBusinessError(() -> client.extractPageId("https://confluence.example.com/display/ENG"),
                "无法从 pageUrl 提取 pageId");
    }

    @Test
    void fetchPageSendsBearerTokenAndParsesBody() {
        server.expect(requestTo(PAGE_URL))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer token-abc"))
                .andRespond(withSuccess("""
                        {"id":"123","title":"需求文档","space":{"key":"ENG"},"version":{"number":5},
                         "body":{"storage":{"value":"<p>正文</p>"}}}
                        """, MediaType.APPLICATION_JSON));

        PageFetchResult result = client.fetchPage("123");

        assertThat(result.success()).isTrue();
        ConfluencePage page = result.page();
        assertThat(page.pageId()).isEqualTo("123");
        assertThat(page.title()).isEqualTo("需求文档");
        assertThat(page.spaceKey()).isEqualTo("ENG");
        assertThat(page.version()).isEqualTo(5);
        assertThat(page.storage()).isEqualTo("<p>正文</p>");
        server.verify();
    }

    @Test
    void fetchPageUsesBasicAuthWhenUsernameConfigured() {
        properties.getConfluence().setUsername("user");
        String expected = "Basic " + Base64.getEncoder()
                .encodeToString("user:token-abc".getBytes(StandardCharsets.UTF_8));
        server.expect(requestTo(PAGE_URL))
                .andExpect(header(HttpHeaders.AUTHORIZATION, expected))
                .andRespond(withSuccess("""
                        {"id":"123","title":"t","body":{"storage":{"value":"<p>x</p>"}}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.fetchPage("123").success()).isTrue();
        server.verify();
    }

    @Test
    void fetchPageReturnsSafeFailureWithoutToken() {
        server.expect(requestTo(PAGE_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        PageFetchResult result = client.fetchPage("123");

        assertThat(result.success()).isFalse();
        assertThat(result.statusCode()).isEqualTo(401);
        assertThat(result.error()).contains("401").doesNotContain("token-abc");
        server.verify();
    }

    @Test
    void fetchPageDoesNotFollowRedirect() {
        server.expect(requestTo(PAGE_URL)).andRespond(withStatus(HttpStatus.FOUND));

        PageFetchResult result = client.fetchPage("123");

        assertThat(result.success()).isFalse();
        assertThat(result.statusCode()).isEqualTo(302);
        server.verify();
    }

    @Test
    void fetchPageRejectsEmptyStorage() {
        server.expect(requestTo(PAGE_URL)).andRespond(withSuccess("""
                {"id":"123","title":"空页面","body":{"storage":{"value":""}}}
                """, MediaType.APPLICATION_JSON));

        PageFetchResult result = client.fetchPage("123");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("没有正文");
    }

    @Test
    void listPagesParsesResults() {
        server.expect(requestTo(LIST_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"results":[
                          {"id":"1","title":"一","space":{"key":"ENG"},"version":{"number":3}},
                          {"id":"2","title":"二","space":{"key":"ENG"},"version":{"number":4}}
                        ]}
                        """, MediaType.APPLICATION_JSON));

        PageListResult result = client.listPages("ENG", null, 10);

        assertThat(result.success()).isTrue();
        assertThat(result.pages()).hasSize(2);
        assertThat(result.pages().get(0).pageId()).isEqualTo("1");
        assertThat(result.pages().get(1).version()).isEqualTo(4);
        assertThat(result.hasMore()).isFalse();
        server.verify();
    }

    @Test
    void listPagesFollowsSameOriginNextLink() {
        String next = "/rest/api/content?spaceKey=ENG&type=page&status=current&limit=50&start=1&expand=version,space";
        server.expect(requestTo(LIST_URL)).andRespond(withSuccess("""
                {"results":[{"id":"1","title":"一","version":{"number":1}}],
                 "_links":{"next":"%s"}}
                """.formatted(next), MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + next))
                .andRespond(withSuccess("""
                        {"results":[{"id":"2","title":"二","version":{"number":1}}]}
                        """, MediaType.APPLICATION_JSON));

        PageListResult result = client.listPages("ENG", null, 10);

        assertThat(result.success()).isTrue();
        assertThat(result.pages()).hasSize(2);
        server.verify();
    }

    @Test
    void listPagesRejectsCrossOriginNextLink() {
        server.expect(requestTo(LIST_URL)).andRespond(withSuccess("""
                {"results":[{"id":"1","title":"一"}],
                 "_links":{"next":"https://evil.example.com/rest/api/content?start=1"}}
                """, MediaType.APPLICATION_JSON));

        PageListResult result = client.listPages("ENG", null, 10);

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("分页链接不合法");
        server.verify();
    }

    @Test
    void listPagesRejectsNextLinkOutsideContentPath() {
        server.expect(requestTo(LIST_URL)).andRespond(withSuccess("""
                {"results":[{"id":"1","title":"一"}],
                 "_links":{"next":"/rest/api/space/ENG"}}
                """, MediaType.APPLICATION_JSON));

        assertThat(client.listPages("ENG", null, 10).success()).isFalse();
    }

    @Test
    void listPagesMarksTruncatedWhenLimitReached() {
        server.expect(requestTo(LIST_URL)).andRespond(withSuccess("""
                {"results":[{"id":"1","title":"一"},{"id":"2","title":"二"}]}
                """, MediaType.APPLICATION_JSON));

        PageListResult result = client.listPages("ENG", null, 1);

        assertThat(result.success()).isTrue();
        assertThat(result.pages()).hasSize(1);
        assertThat(result.hasMore()).isTrue();
        assertThat(result.nextStart()).isEqualTo(1);
    }

    @Test
    void listPagesStartsFromRequestedOffset() {
        String url = BASE
                + "/rest/api/content?spaceKey=ENG&type=page&status=current&limit=50&start=20"
                + "&expand=version,space";
        server.expect(requestTo(url)).andRespond(withSuccess("""
                {"results":[{"id":"21","title":"二十一"}],
                 "_links":{"next":"/rest/api/content?spaceKey=ENG&limit=50&start=21"}}
                """, MediaType.APPLICATION_JSON));

        PageListResult result = client.listPages("ENG", null, 1, 20);

        assertThat(result.success()).isTrue();
        assertThat(result.pages()).hasSize(1);
        assertThat(result.pages().get(0).pageId()).isEqualTo("21");
        assertThat(result.hasMore()).isTrue();
        assertThat(result.nextStart()).isEqualTo(21);
    }

    @Test
    void rejectsKnownNonConfluenceSourcesWithActionableMessage() {
        assertBusinessError(() -> client.rejectUnsupportedSource(
                "https://fxcktc.yuque.com/odbrqo/iy538z/fw6m46kwmvpm2onk"), "语雀");
        assertBusinessError(() -> client.rejectUnsupportedSource(
                "https://acme.feishu.cn/docx/abc"), "飞书");
        assertBusinessError(() -> client.rejectUnsupportedSource(
                "https://www.notion.so/page"), "Notion");
        assertBusinessError(() -> client.rejectUnsupportedSource(
                "https://docs.qq.com/doc/abc"), "腾讯文档");

        client.rejectUnsupportedSource("https://confluence.example.com/pages/123/x");
        client.rejectUnsupportedSource(null);
        client.rejectUnsupportedSource("not-a-url");
    }

    @Test
    void hostNotAllowedMessageListsActualHostAndAllowlist() {
        assertThatThrownBy(() -> client.extractPageId("https://other.example.com/pages/1/x"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ResultCode.PARAM_ERROR.getCode());
                    assertThat(e.getMessage())
                            .contains("other.example.com")
                            .contains("confluence.example.com");
                });
    }

    @Test
    void statusReportsConfigurationWithoutThrowing() {
        assertThat(client.status().configured()).isTrue();
        assertThat(client.status().baseUrlHost()).isEqualTo("confluence.example.com");

        ConfluenceClient disabled = clientWith(c -> c.setEnabled(false));
        assertThat(disabled.status().configured()).isFalse();
        assertThat(disabled.status().reason()).contains("未启用");
    }

    @Test
    void rejectsInvalidSpaceKeyAndLimit() {
        assertBusinessError(() -> client.listPages("../secret", null, 10), "spaceKey");
        assertBusinessError(() -> client.listPages("ENG", null, 0), "limit");
    }

    private ConfluenceClient clientWith(
            java.util.function.Consumer<KnowledgeProperties.Confluence> customizer) {
        KnowledgeProperties fresh = new KnowledgeProperties();
        fresh.getConfluence().setEnabled(true);
        fresh.getConfluence().setBaseUrl(BASE + "/");
        fresh.getConfluence().setToken("token-abc");
        fresh.getConfluence().setHostAllowlist(List.of("confluence.example.com"));
        customizer.accept(fresh.getConfluence());
        return new ConfluenceClient(restTemplate, objectMapper, fresh);
    }

    private void assertBusinessError(Runnable action, String messagePart) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isIn(
                            ResultCode.PARAM_ERROR.getCode(),
                            ResultCode.BUSINESS_ERROR.getCode(),
                            ResultCode.CONFLUENCE_UNAVAILABLE.getCode());
                    assertThat(e.getMessage()).contains(messagePart);
                });
    }
}

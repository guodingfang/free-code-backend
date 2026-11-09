package com.free.knowledge.client.embedding;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.config.KnowledgeProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class EmbeddingClientTest {

    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final RestTemplate restTemplate = new RestTemplate();
    private final MockRestServiceServer server =
            MockRestServiceServer.bindTo(restTemplate).build();
    private final EmbeddingClient client =
            new EmbeddingClient(restTemplate, new ObjectMapper(), properties);

    @BeforeEach
    void setUp() {
        properties.getEmbedding().setEnabled(true);
        properties.getEmbedding().setBaseUrl("http://embedding.local/v1/");
        properties.getEmbedding().setApiKey("secret-key");
        properties.getEmbedding().setModel("bge-m3");
    }

    @Test
    void sendsModelAndBearerAndParsesVector() {
        server.expect(requestTo("http://embedding.local/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer secret-key"))
                .andExpect(jsonPath("$.model").value("bge-m3"))
                .andExpect(jsonPath("$.input[0]").value("hello"))
                .andRespond(withSuccess(
                        "{\"data\":[{\"embedding\":[0.1,0.2,0.3]}]}",
                        MediaType.APPLICATION_JSON));

        EmbeddingClient.EmbeddingCallResult result = client.embed("hello");

        assertThat(result.success()).isTrue();
        assertThat(result.dimension()).isEqualTo(3);
        assertThat(result.vector()).containsExactly(0.1, 0.2, 0.3);
        assertThat(result.message()).isNull();
        server.verify();
    }

    @Test
    void notConfiguredDoesNotCallUpstream() {
        properties.getEmbedding().setBaseUrl("");

        EmbeddingClient.EmbeddingCallResult result = client.embed("hello");

        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("base-url");
        server.verify();
    }

    @Test
    void httpErrorBecomesFailureInsteadOfThrowing() {
        server.expect(requestTo("http://embedding.local/v1/embeddings"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        EmbeddingClient.EmbeddingCallResult result = client.embed("hello");

        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("上游返回错误");
        server.verify();
    }

    @Test
    void invalidResponseBecomesFailure() {
        server.expect(requestTo("http://embedding.local/v1/embeddings"))
                .andRespond(withSuccess("not-json", MediaType.APPLICATION_JSON));

        EmbeddingClient.EmbeddingCallResult result = client.embed("hello");

        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("响应解析失败");
    }

    @Test
    void batchSendsArrayAndOrdersByIndex() {
        server.expect(requestTo("http://embedding.local/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.input[0]").value("a"))
                .andExpect(jsonPath("$.input[1]").value("b"))
                .andRespond(withSuccess(
                        "{\"data\":["
                                + "{\"index\":1,\"embedding\":[0.2,0.3]},"
                                + "{\"index\":0,\"embedding\":[0.0,0.1]}]}",
                        MediaType.APPLICATION_JSON));

        EmbeddingClient.EmbeddingBatchResult result = client.embedBatch(List.of("a", "b"));

        assertThat(result.success()).isTrue();
        assertThat(result.dimension()).isEqualTo(2);
        assertThat(result.vectors()).hasSize(2);
        assertThat(result.vectors().get(0)).containsExactly(0.0, 0.1);
        assertThat(result.vectors().get(1)).containsExactly(0.2, 0.3);
        server.verify();
    }

    @Test
    void batchRejectsSizeMismatch() {
        server.expect(requestTo("http://embedding.local/v1/embeddings"))
                .andRespond(withSuccess(
                        "{\"data\":[{\"index\":0,\"embedding\":[0.1]}]}",
                        MediaType.APPLICATION_JSON));

        EmbeddingClient.EmbeddingBatchResult result = client.embedBatch(List.of("a", "b"));

        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("响应数量不一致");
    }
}

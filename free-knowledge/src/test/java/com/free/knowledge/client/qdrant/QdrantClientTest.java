package com.free.knowledge.client.qdrant;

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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class QdrantClientTest {

    private static final String BASE = "http://qdrant.local:6333";
    private static final String COLLECTION_URL = BASE + "/collections/rq_chunks_v1";

    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final RestTemplate restTemplate = new RestTemplate();
    private final MockRestServiceServer server =
            MockRestServiceServer.bindTo(restTemplate).build();
    private final QdrantClient client =
            new QdrantClient(restTemplate, new ObjectMapper(), properties);

    @BeforeEach
    void setUp() {
        properties.getQdrant().setEnabled(true);
        properties.getQdrant().setUrl(BASE + "/");
        properties.getQdrant().setCollection("rq_chunks_v1");
        properties.getQdrant().setApiKey("qdrant-key");
    }

    @Test
    void searchSendsVectorAndFilterAndParsesHits() {
        server.expect(requestTo(COLLECTION_URL + "/points/search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("api-key", "qdrant-key"))
                .andExpect(jsonPath("$.limit").value(10))
                .andExpect(jsonPath("$.with_payload").value(false))
                .andExpect(jsonPath("$.filter.must[0].key").value("docStatus"))
                .andExpect(jsonPath("$.filter.must[0].match.any[0]").value("active"))
                .andExpect(jsonPath("$.filter.must[1].key").value("moduleId"))
                .andExpect(jsonPath("$.filter.must[1].match.value").value(12))
                .andRespond(withSuccess(
                        "{\"result\":[{\"id\":123,\"score\":0.91},{\"id\":456,\"score\":0.5}]}",
                        MediaType.APPLICATION_JSON));

        QdrantClient.QdrantSearchResult result = client.search(List.of(0.1, 0.2),
                new QdrantClient.QdrantFilter()
                        .matchAny("docStatus", List.of("active"))
                        .match("moduleId", 12L),
                10);

        assertThat(result.success()).isTrue();
        assertThat(result.hits()).extracting(QdrantClient.QdrantHit::id)
                .containsExactly(123L, 456L);
        assertThat(result.hits().get(0).score()).isEqualTo(0.91);
        server.verify();
    }

    @Test
    void searchFailureIsReportedInsteadOfThrowing() {
        server.expect(requestTo(COLLECTION_URL + "/points/search"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        QdrantClient.QdrantSearchResult result = client.search(List.of(0.1),
                new QdrantClient.QdrantFilter(), 10);

        assertThat(result.success()).isFalse();
        assertThat(result.hits()).isEmpty();
    }

    @Test
    void createsCollectionWithPayloadIndexesWhenMissing() {
        server.expect(requestTo(COLLECTION_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(COLLECTION_URL))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.vectors.size").value(1024))
                .andExpect(jsonPath("$.vectors.distance").value("Cosine"))
                .andRespond(withSuccess("{\"result\":true}", MediaType.APPLICATION_JSON));
        for (int i = 0; i < 9; i++) {
            server.expect(requestTo(COLLECTION_URL + "/index?wait=false"))
                    .andExpect(method(HttpMethod.PUT))
                    .andRespond(withSuccess("{\"result\":true}", MediaType.APPLICATION_JSON));
        }

        boolean ready = client.ensureCollection(1024);

        assertThat(ready).isTrue();
        server.verify();
    }

    @Test
    void existingCollectionWithDifferentDimensionIsRejected() {
        server.expect(requestTo(COLLECTION_URL))
                .andRespond(withSuccess(
                        "{\"result\":{\"config\":{\"params\":{\"vectors\":{\"size\":768}}}}}",
                        MediaType.APPLICATION_JSON));

        boolean ready = client.ensureCollection(1024);

        assertThat(ready).isFalse();
        server.verify();
    }

    @Test
    void upsertSendsPointIdVectorAndPayload() {
        server.expect(requestTo(COLLECTION_URL + "/points?wait=false"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.points[0].id").value(123))
                .andExpect(jsonPath("$.points[0].vector[0]").value(0.1))
                .andExpect(jsonPath("$.points[0].payload.documentId").value(9))
                .andRespond(withSuccess("{\"result\":{}}", MediaType.APPLICATION_JSON));

        boolean ok = client.upsert(List.of(new QdrantClient.QdrantPoint(
                123L, List.of(0.1, 0.2), Map.of("documentId", 9L))));

        assertThat(ok).isTrue();
        server.verify();
    }

    @Test
    void deleteByDocumentVersionUsesFilter() {
        server.expect(requestTo(COLLECTION_URL + "/points/delete?wait=false"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.filter.must[0].key").value("documentId"))
                .andExpect(jsonPath("$.filter.must[0].match.value").value(9))
                .andExpect(jsonPath("$.filter.must[1].key").value("version"))
                .andExpect(jsonPath("$.filter.must[1].match.value").value(2))
                .andRespond(withSuccess("{\"result\":{}}", MediaType.APPLICATION_JSON));

        boolean ok = client.deleteByDocumentVersion(9L, 2);

        assertThat(ok).isTrue();
        server.verify();
    }

    @Test
    void notConfiguredShortCircuits() {
        properties.getQdrant().setEnabled(false);

        assertThat(client.isConfigured()).isFalse();
        assertThat(client.upsert(List.of(new QdrantClient.QdrantPoint(
                1L, List.of(0.1), Map.of())))).isFalse();
        server.verify();
    }
}

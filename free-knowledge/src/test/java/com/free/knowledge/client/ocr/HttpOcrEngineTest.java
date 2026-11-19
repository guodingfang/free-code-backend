package com.free.knowledge.client.ocr;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.exception.BusinessException;
import com.free.knowledge.config.KnowledgeProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class HttpOcrEngineTest {

    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final RestTemplate restTemplate = new RestTemplate();
    private final MockRestServiceServer server =
            MockRestServiceServer.bindTo(restTemplate).build();
    private final HttpOcrEngine engine = new HttpOcrEngine(restTemplate, restTemplate,
            new ObjectMapper(), properties);

    @BeforeEach
    void setUp() {
        properties.getOcr().setEnabled(true);
        properties.getOcr().setBaseUrl("http://ocr.local/");
        properties.getOcr().setApiKey("ocr-token");
        properties.getOcr().setLang("ch");
    }

    @Test
    void sendsImageAndParsesLines() {
        server.expect(requestTo("http://ocr.local/ocr"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Token", "ocr-token"))
                .andExpect(jsonPath("$.format").value("png"))
                .andExpect(jsonPath("$.lang").value("ch"))
                .andExpect(jsonPath("$.return_bbox").value(true))
                .andRespond(withSuccess("""
                        {"engine":"rapidocr","engineVersion":"1.4.0","model":"pp-ocrv4",
                         "text":"第一行\\n第二行","confidence":0.93,
                         "lines":[{"text":"第一行","confidence":0.95,"box":[1,2,3,4]}],
                         "blocks":[],"durationMs":12}
                        """, MediaType.APPLICATION_JSON));

        OcrEngine.OcrResult result = engine.recognize(new byte[]{1, 2, 3}, "png",
                OcrOptions.of("ch"));

        assertThat(result.text()).isEqualTo("第一行\n第二行");
        assertThat(result.confidence()).isEqualTo(0.93);
        assertThat(result.lines()).hasSize(1);
        assertThat(result.lines().get(0).box()).containsExactly(1, 2, 3, 4);
        assertThat(result.model()).isEqualTo("pp-ocrv4");
        server.verify();
    }

    @Test
    void mapsRateLimitToUpstreamCode() {
        server.expect(requestTo("http://ocr.local/ocr"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> engine.recognize(new byte[]{1}, "png", OcrOptions.of("ch")))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1204);
                    assertThat(e.getMessage()).contains("并发");
                });
    }

    @Test
    void mapsUnavailableToUnavailableCodeWithoutCallingUpstream() {
        properties.getOcr().setBaseUrl("");

        assertThatThrownBy(() -> engine.recognize(new byte[]{1}, "png", OcrOptions.of("ch")))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1203);
                    assertThat(e.getMessage()).contains("base-url");
                });
        server.verify();
    }

    @Test
    void invalidResponseBecomesUpstreamFailure() {
        server.expect(requestTo("http://ocr.local/ocr"))
                .andRespond(withSuccess("not-json", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> engine.recognize(new byte[]{1}, "png", OcrOptions.of("ch")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1204));
    }

    @Test
    void healthReportsReadyAndNotReady() {
        server.expect(requestTo("http://ocr.local/health"))
                .andRespond(withSuccess(
                        "{\"status\":\"ok\",\"engine\":\"rapidocr\",\"model\":\"pp-ocrv4\","
                                + "\"warmed\":true}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ocr.local/health"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":\"warming\",\"warmed\":false,"
                                + "\"detail\":\"模型加载中\"}"));

        OcrEngine.OcrHealth ready = engine.health();
        OcrEngine.OcrHealth warming = engine.health();

        assertThat(ready.reachable()).isTrue();
        assertThat(ready.model()).isEqualTo("pp-ocrv4");
        assertThat(warming.reachable()).isFalse();
        assertThat(warming.reason()).contains("模型加载中");
        server.verify();
    }

    @Test
    void infoFallsBackToConfiguredEngineWhenVersionUnavailable() {
        properties.getOcr().setEngine("rapidocr");
        server.expect(requestTo("http://ocr.local/version"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        OcrEngine.OcrEngineInfo info = engine.info();

        assertThat(info.engine()).isEqualTo("rapidocr");
        assertThat(info.engineVersion()).isEqualTo("unknown");
        server.verify();
    }

    @Test
    void infoReadsVersionEndpoint() {
        server.expect(requestTo("http://ocr.local/version"))
                .andRespond(withSuccess(
                        "{\"engine\":\"rapidocr\",\"engineVersion\":\"1.4.0\",\"model\":\"pp-ocrv4\"}",
                        MediaType.APPLICATION_JSON));

        OcrEngine.OcrEngineInfo info = engine.info();

        assertThat(info.engine()).isEqualTo("rapidocr");
        assertThat(info.engineVersion()).isEqualTo("1.4.0");
        assertThat(info.model()).isEqualTo("pp-ocrv4");
        server.verify();
    }
}

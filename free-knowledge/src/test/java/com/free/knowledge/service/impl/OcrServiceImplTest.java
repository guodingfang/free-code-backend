package com.free.knowledge.service.impl;

import com.free.common.exception.BusinessException;
import com.free.knowledge.client.ocr.OcrEngine;
import com.free.knowledge.client.ocr.OcrOptions;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.service.OcrService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OcrServiceImplTest {

    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final StubEngine engine = new StubEngine();

    @BeforeEach
    void setUp() {
        properties.getOcr().setEnabled(true);
        properties.getOcr().setBaseUrl("http://ocr.local");
        properties.getOcr().setDpi(72);
        // 默认关闭「短文本即低质」的判定，单测里的正文都很短；该规则由专门用例覆盖
        properties.getOcr().setMinCharsPerPage(0);
    }

    private OcrService service() {
        return new OcrServiceImpl(engine, properties);
    }

    @Test
    void recognizesImageAndKeepsDimensions() throws Exception {
        engine.text = "  第一行\n\n\n第二行  ";

        OcrPage page = service().recognizeImage(png(120, 80), 1);

        assertThat(page.pageNo()).isEqualTo(1);
        assertThat(page.text()).isEqualTo("第一行\n\n第二行");
        assertThat(page.width()).isEqualTo(120);
        assertThat(page.height()).isEqualTo(80);
        assertThat(page.confidence()).isEqualTo(0.9);
        assertThat(page.lowConfidence()).isFalse();
        assertThat(engine.calls).isEqualTo(1);
    }

    @Test
    void rejectsImageOverByteLimit() {
        properties.getOcr().setMaxImageBytes(4);

        assertThatThrownBy(() -> service().recognizeImage(png(10, 10), 1))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("图片超过 OCR 上限");
                });
    }

    @Test
    void rejectsUnknownImageFormat() {
        assertThatThrownBy(() -> service().recognizeImage("not-an-image".getBytes(), 1))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    @Test
    void fallsBackToLinesWhenTextIsEmpty() throws Exception {
        engine.text = "";
        engine.lines = List.of(
                new OcrEngine.OcrLine("第一行", 0.9, List.of()),
                new OcrEngine.OcrLine("第二行", 0.9, List.of()));

        OcrPage page = service().recognizeImage(png(10, 10), 1);

        assertThat(page.text()).isEqualTo("第一行\n第二行");
    }

    @Test
    void marksLowConfidencePagesWithoutFailing() throws Exception {
        engine.confidence = 0.2;

        OcrPage page = service().recognizeImage(png(10, 10), 1);

        assertThat(page.lowConfidence()).isTrue();
    }

    @Test
    void marksPagesWithTooFewCharsWithoutFailing() throws Exception {
        properties.getOcr().setMinCharsPerPage(20);
        engine.text = "只有几字";

        OcrPage page = service().recognizeImage(png(10, 10), 1);

        assertThat(page.text()).isEqualTo("只有几字");
        assertThat(page.lowConfidence()).isTrue();
    }

    @Test
    void unknownOcrIsReportedAsUnavailable() {
        engine.configured = false;

        assertThatThrownBy(() -> service().recognizeImage(png(10, 10), 1))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1203);
                });
    }

    @Test
    void buildsMarkdownWithOptionalPageMarkers() {
        OcrService service = service();
        List<OcrPage> pages = List.of(
                new OcrPage(1, "第一页", 0.9, false, 10, 10, "stub", "m"),
                new OcrPage(2, "第二页", 0.9, false, 10, 10, "stub", "m"));

        assertThat(service.markdown(pages)).isEqualTo("第一页\n\n第二页");

        properties.getOcr().setPageMarkers(true);
        assertThat(service.markdown(pages))
                .isEqualTo("<!-- page:1 -->\n\n第一页\n\n<!-- page:2 -->\n\n第二页");
    }

    @Test
    void recognizesEveryPdfPageAndReportsProgress() throws Exception {
        List<Integer> progress = new ArrayList<>();
        engine.text = "页面正文";

        List<OcrPage> pages = service().recognizePdf(twoPagePdf(), (done, total) -> {
            progress.add(done);
            assertThat(total).isEqualTo(2);
        });

        assertThat(pages).hasSize(2);
        assertThat(pages.get(0).pageNo()).isEqualTo(1);
        assertThat(pages.get(1).pageNo()).isEqualTo(2);
        assertThat(progress).containsExactly(1, 2);
        assertThat(engine.calls).isEqualTo(2);
    }

    @Test
    void rejectsPdfOverPageLimit() throws Exception {
        properties.getOcr().setMaxPages(1);

        assertThatThrownBy(() -> service().recognizePdf(twoPagePdf(), null))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("页数超过 OCR 上限");
                });
    }

    @Test
    void parserVersionIsShortAndStable() {
        OcrService service = service();

        String first = service.parserVersion("pdf-ocr");
        String second = service.parserVersion("pdf-ocr");

        assertThat(first).startsWith("ocr-v1-").hasSize(15);
        assertThat(first).isEqualTo(second);
        assertThat(service.parserVersion("image-ocr")).isNotEqualTo(first);
    }

    private byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        }
    }

    private byte[] twoPagePdf() throws Exception {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.addPage(new PDPage());
            document.save(out);
            return out.toByteArray();
        }
    }

    /** 只实现 OCR 编排用到的部分，避免测试依赖真实 HTTP 服务 */
    private static final class StubEngine implements OcrEngine {

        private boolean configured = true;
        private String text = "正文";
        private double confidence = 0.9;
        private List<OcrLine> lines = List.of();
        private int calls;

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public boolean isConfigured() {
            return configured;
        }

        @Override
        public OcrEngineInfo info() {
            return new OcrEngineInfo("stub", "1.0", "stub-model");
        }

        @Override
        public OcrHealth health() {
            return configured
                    ? new OcrHealth(true, "ok", "stub", "stub-model", null)
                    : OcrHealth.unreachable("未配置");
        }

        @Override
        public OcrResult recognize(byte[] image, String imageFormat, OcrOptions options) {
            calls++;
            return new OcrResult(text, confidence, lines, "stub", "stub-model", 1L);
        }
    }
}

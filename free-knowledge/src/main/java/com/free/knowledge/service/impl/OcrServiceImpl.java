package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.ocr.OcrEngine;
import com.free.knowledge.client.ocr.OcrOptions;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.model.vo.OcrStatusVO;
import com.free.knowledge.parser.support.ImageFormats;
import com.free.knowledge.service.OcrService;
import com.free.knowledge.service.support.OcrMarkdownBuilder;
import com.free.knowledge.util.HashUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * OCR 编排实现。
 * <p>
 * 关键约束：
 * <ul>
 *   <li>页图渲染在 Java 侧完成（PDFBox / ImageIO），Python 服务只吃单张图片 —— 不把 PDF 甩给上游，
 *       避免重复解析、也缩小上游的攻击面；</li>
 *   <li>像素数与字节数在渲染前校验，防止超大页面直接 OOM；</li>
 *   <li>并发用信号量卡住（OCR 是 CPU/GPU 密集操作），排队超时映射为 1204 而不是无限等待；</li>
 *   <li>上游失败只会得到 1203 / 1204，绝不冒泡成 5000。</li>
 * </ul>
 */
@Slf4j
@Service
public class OcrServiceImpl implements OcrService {

    private static final float PDF_DPI_BASE = 72f;

    private final OcrEngine engine;
    private final KnowledgeProperties properties;
    private final Semaphore slots;

    private volatile OcrStatusVO cachedStatus;
    private volatile long cachedStatusAt;

    public OcrServiceImpl(OcrEngine engine, KnowledgeProperties properties) {
        this.engine = engine;
        this.properties = properties;
        this.slots = new Semaphore(Math.max(1, properties.getOcr().getMaxConcurrency()), true);
    }

    @Override
    public boolean isConfigured() {
        return engine.isConfigured();
    }

    @Override
    public OcrStatusVO status() {
        KnowledgeProperties.Ocr config = properties.getOcr();
        long now = System.currentTimeMillis();
        OcrStatusVO cached = cachedStatus;
        long ttlMillis = Math.max(0, config.getStatusCacheSeconds()) * 1000L;
        if (cached != null && ttlMillis > 0 && now - cachedStatusAt < ttlMillis) {
            return cached;
        }
        OcrStatusVO status = buildStatus(config);
        cachedStatus = status;
        cachedStatusAt = now;
        return status;
    }

    @Override
    public OcrPage recognizeImage(byte[] image, int pageNo) {
        KnowledgeProperties.Ocr config = properties.getOcr();
        requireConfigured(config);
        if (image == null || image.length == 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "OCR 输入为空");
        }
        if (config.getMaxImageBytes() > 0 && image.length > config.getMaxImageBytes()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "图片超过 OCR 上限 " + (config.getMaxImageBytes() / 1024 / 1024) + "MB");
        }
        String format = ImageFormats.detect(image);
        if (format == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "无法识别的图片格式，仅支持 png / jpg / jpeg / bmp / tiff");
        }
        ImageMeta meta = readImageMeta(image);
        if (meta == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "图片损坏或无法读取尺寸");
        }
        long pixels = (long) meta.width() * meta.height();
        if (config.getMaxPixelsPerPage() > 0 && pixels > config.getMaxPixelsPerPage()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "图片像素数超过上限（" + pixels + " > " + config.getMaxPixelsPerPage() + "）");
        }

        acquireSlot(config);
        OcrEngine.OcrResult result;
        try {
            result = engine.recognize(image, format, OcrOptions.of(config.getLang()));
        } finally {
            slots.release();
        }

        String text = OcrMarkdownBuilder.normalize(result.text());
        if (text.isEmpty() && !result.lines().isEmpty()) {
            text = OcrMarkdownBuilder.fromLines(
                    result.lines().stream().map(OcrEngine.OcrLine::text).toList());
        }
        double confidence = result.confidence();
        boolean lowConfidence = confidence < config.getMinConfidence()
                || text.length() < Math.max(0, config.getMinCharsPerPage());
        return new OcrPage(pageNo, text, confidence, lowConfidence,
                meta.width(), meta.height(), result.engine(), result.model());
    }

    @Override
    public List<OcrPage> recognizePdf(byte[] pdf, BiConsumer<Integer, Integer> progress) {
        KnowledgeProperties.Ocr config = properties.getOcr();
        requireConfigured(config);
        if (pdf == null || pdf.length == 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "PDF 内容为空");
        }
        List<OcrPage> pages = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(pdf)) {
            if (document.isEncrypted()) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "PDF 已加密，无法解析，请解除密码后重试");
            }
            int pageCount = document.getNumberOfPages();
            if (pageCount <= 0) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "PDF 没有页面");
            }
            if (config.getMaxPages() > 0 && pageCount > config.getMaxPages()) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "PDF 页数超过 OCR 上限（" + pageCount + " > " + config.getMaxPages() + "）");
            }
            // 注意：这里**不**检查 maxSyncPages —— 那是同步路径的限制，
            // 异步任务（document_ocr）本来就是为了处理超过同步上限的扫描件。
            // 同步路径由 PdfOcrDocumentParser 自己按 maxSyncPages 拦。
            float scale = Math.max(config.getDpi(), 72) / PDF_DPI_BASE;
            PDFRenderer renderer = new PDFRenderer(document);
            for (int index = 0; index < pageCount; index++) {
                assertPagePixels(document.getPage(index), scale, config);
                byte[] jpeg = renderJpeg(renderer, index, config.getDpi());
                pages.add(recognizeImage(jpeg, index + 1));
                if (progress != null) {
                    progress.accept(index + 1, pageCount);
                }
            }
            return pages;
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "PDF 文件损坏或无法读取");
        }
    }

    @Override
    public String parserVersion(String parserId) {
        KnowledgeProperties.Ocr config = properties.getOcr();
        OcrEngine.OcrEngineInfo info = engine.info();
        String raw = String.join("|",
                parserId == null ? "" : parserId,
                nullToEmpty(info.engine()),
                nullToEmpty(info.engineVersion()),
                nullToEmpty(info.model()),
                String.valueOf(config.getDpi()),
                nullToEmpty(config.getLang()),
                config.isPageMarkers() ? "page-on" : "page-off");
        return "ocr-v1-" + HashUtils.sha256(raw).substring(0, 8);
    }

    @Override
    public String markdown(List<OcrPage> pages) {
        return OcrMarkdownBuilder.build(pages, properties.getOcr().isPageMarkers());
    }

    @Override
    public byte[] renderPage(byte[] pdf, int pageNo) {
        KnowledgeProperties.Ocr config = properties.getOcr();
        if (pdf == null || pdf.length == 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "PDF 内容为空");
        }
        if (pageNo <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "page 必须是 1 起");
        }
        try (PDDocument document = Loader.loadPDF(pdf)) {
            if (document.isEncrypted()) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "PDF 已加密，无法预览原页");
            }
            int pageCount = document.getNumberOfPages();
            if (pageNo > pageCount) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "页码超出范围（" + pageNo + " > " + pageCount + "）");
            }
            float scale = Math.max(config.getDpi(), 72) / PDF_DPI_BASE;
            assertPagePixels(document.getPage(pageNo - 1), scale, config);
            PDFRenderer renderer = new PDFRenderer(document);
            return renderJpeg(renderer, pageNo - 1, config.getDpi());
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "PDF 文件损坏或无法读取");
        }
    }

    @Override
    public int maxSyncPages() {
        return properties.getOcr().getMaxSyncPages();
    }

    @Override
    public int maxPages() {
        return properties.getOcr().getMaxPages();
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private OcrStatusVO buildStatus(KnowledgeProperties.Ocr config) {
        OcrStatusVO vo = new OcrStatusVO();
        vo.setEnabled(engine.isEnabled());
        vo.setConfigured(engine.isConfigured());
        vo.setMaxPages(config.getMaxPages());
        vo.setMaxSyncPages(config.getMaxSyncPages());
        vo.setMaxImageBytes(config.getMaxImageBytes());
        vo.setMinConfidence(config.getMinConfidence());
        vo.setDpi(config.getDpi());
        vo.setPageMarkers(config.isPageMarkers());

        if (!engine.isConfigured()) {
            vo.setReachable(false);
            vo.setEngine(config.getEngine());
            vo.setReason(unavailableReason(config));
            return vo;
        }
        OcrEngine.OcrHealth health = engine.health();
        OcrEngine.OcrEngineInfo info = engine.info();
        vo.setReachable(health.reachable());
        vo.setEngine(nonBlank(health.engine(), info.engine()));
        vo.setModel(nonBlank(health.model(), info.model()));
        vo.setVersion(info.engineVersion());
        vo.setReason(health.reachable() ? null : nonBlank(health.reason(), "OCR 服务未就绪"));
        return vo;
    }

    private void requireConfigured(KnowledgeProperties.Ocr config) {
        if (!engine.isConfigured()) {
            throw new BusinessException(ResultCode.OCR_UNAVAILABLE, unavailableReason(config));
        }
    }

    private String unavailableReason(KnowledgeProperties.Ocr config) {
        if (!config.isEnabled()) {
            return "OCR 未启用（knowledge.ocr.enabled=false），扫描件与图片暂不支持";
        }
        String baseUrl = config.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            return "OCR 未配置 base-url（KNOWLEDGE_OCR_BASE_URL），扫描件与图片暂不支持";
        }
        return "OCR base-url 必须是 http(s) 地址";
    }

    private void acquireSlot(KnowledgeProperties.Ocr config) {
        long timeoutMillis = config.getAcquireTimeout() == null
                ? 30_000L
                : Math.max(1L, config.getAcquireTimeout().toMillis());
        try {
            if (!slots.tryAcquire(timeoutMillis, TimeUnit.MILLISECONDS)) {
                throw new BusinessException(ResultCode.OCR_UPSTREAM,
                        "OCR 并发已满（上限 " + config.getMaxConcurrency() + "），请稍后重试");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.OCR_UPSTREAM, "OCR 调用被中断，请重试");
        }
    }

    private void assertPagePixels(PDPage page, float scale, KnowledgeProperties.Ocr config) {
        PDRectangle box = page.getCropBox() == null ? page.getMediaBox() : page.getCropBox();
        if (box == null) {
            return;
        }
        long width = Math.round(box.getWidth() * scale);
        long height = Math.round(box.getHeight() * scale);
        long pixels = width * height;
        if (config.getMaxPixelsPerPage() > 0 && pixels > config.getMaxPixelsPerPage()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "PDF 单页渲染像素数超过上限（" + pixels + " > "
                            + config.getMaxPixelsPerPage() + "），请降低 DPI 或拆分文档");
        }
    }

    private byte[] renderJpeg(PDFRenderer renderer, int index, int dpi) throws IOException {
        BufferedImage image = renderer.renderImageWithDPI(index, Math.max(dpi, 72), ImageType.RGB);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, "jpg", out)) {
                throw new IOException("当前 JRE 不支持 JPEG 编码");
            }
            return out.toByteArray();
        }
    }

    private ImageMeta readImageMeta(byte[] image) {
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(image))) {
            if (stream == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                return new ImageMeta(reader.getWidth(0), reader.getHeight(0));
            } finally {
                reader.dispose();
            }
        } catch (Exception e) {
            log.debug("读取图片尺寸失败: {}", e.getMessage());
            return null;
        }
    }

    private String nonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record ImageMeta(int width, int height) {
    }
}

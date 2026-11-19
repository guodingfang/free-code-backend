package com.free.knowledge.service.support;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;

/**
 * PDF 快速探测：页数 + 是否有文本层。
 * <p>
 * 只用于「决定要不要走异步 OCR / 要不要 OCR」这类路由判断，不产出正文。
 * 抽前几页即可：真正的正文抽取仍由 {@code PdfDocumentParser} 负责，
 * 这里多抽一遍是刻意的 —— 路由判断不能依赖完整解析的副作用。
 */
public final class PdfInspector {

    /** 抽几页判断文本层；扫描件通常整篇无文本，抽 3 页足够 */
    private static final int PROBE_PAGES = 3;
    /** 前几页累计超过这个字符数就认为有文本层 */
    private static final int TEXT_LAYER_THRESHOLD = 40;

    private PdfInspector() {
    }

    /**
     * @param pageCount    页数；探测失败为 0
     * @param hasTextLayer 前几页是否有可提取文本
     * @param encrypted    是否加密（加密 PDF 无法走 OCR，应由上层直接报错）
     * @param readable     是否成功打开
     */
    public record PdfInspection(int pageCount, boolean hasTextLayer,
                                boolean encrypted, boolean readable) {

        public static PdfInspection unreadable() {
            return new PdfInspection(0, false, false, false);
        }
    }

    public static PdfInspection inspect(byte[] content) {
        if (content == null || content.length == 0) {
            return PdfInspection.unreadable();
        }
        try (PDDocument document = Loader.loadPDF(content)) {
            int pageCount = document.getNumberOfPages();
            if (document.isEncrypted()) {
                return new PdfInspection(pageCount, false, true, true);
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(1);
            stripper.setEndPage(Math.min(Math.max(pageCount, 1), PROBE_PAGES));
            String text = stripper.getText(document);
            int chars = text == null ? 0 : text.replaceAll("\\s+", "").length();
            return new PdfInspection(pageCount, chars >= TEXT_LAYER_THRESHOLD, false, true);
        } catch (InvalidPasswordException e) {
            return new PdfInspection(0, false, true, false);
        } catch (Exception e) {
            return PdfInspection.unreadable();
        }
    }
}

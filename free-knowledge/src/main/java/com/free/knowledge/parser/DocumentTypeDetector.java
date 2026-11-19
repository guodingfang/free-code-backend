package com.free.knowledge.parser;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.parser.support.ImageFormats;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 上传文件格式判定：扩展名优先，magic bytes 交叉校验。
 * <p>
 * 浏览器上报的 Content-Type 只作为无扩展名时的线索，不作为安全依据。
 */
@Component
@RequiredArgsConstructor
public class DocumentTypeDetector {

    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};
    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};
    private static final byte[] OLE2_MAGIC = {
            (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
            (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
    };
    private static final Set<String> DOCX_REQUIRED_ENTRIES =
            Set.of("[Content_Types].xml", "word/document.xml");

    private final KnowledgeProperties properties;

    public DocumentFormat detect(ParseInput input) {
        if (input == null || input.size() == 0) {
            throw DocumentParseException.invalid("上传文件为空（文件大小为 0）");
        }
        if (input.origin() == ParseInput.Origin.CONFLUENCE) {
            return DocumentFormat.CONFLUENCE_STORAGE;
        }

        String extension = input.extension();
        if ("doc".equals(extension)) {
            throw DocumentParseException.unsupported(
                    "不支持旧版 .doc 文件，请另存为 .docx 后重试");
        }
        if (extension.isEmpty()) {
            extension = fromMediaType(input.mediaType());
            if (extension.isEmpty()) {
                throw DocumentParseException.unsupported(
                        "无法识别文件类型，请使用 md / txt / pdf / docx 文件");
            }
        }

        Set<String> allowed = new HashSet<>(
                properties.getUpload().getAllowedExtensions().stream()
                        .map(item -> item.toLowerCase(Locale.ROOT))
                        .toList());
        String allowedText = String.join(" / ",
                properties.getUpload().getAllowedExtensions().stream()
                        .map(item -> "." + item.toLowerCase(Locale.ROOT))
                        .toList());
        if (!allowed.contains(extension)) {
            throw DocumentParseException.unsupported(
                    "不支持的文件类型 ." + extension + "，仅支持 " + allowedText);
        }

        byte[] content = input.content();
        return switch (extension) {
            case "pdf" -> {
                if (!containsPdfMagic(content)) {
                    throw DocumentParseException.invalid(
                            "文件扩展名是 .pdf，但内容不是有效的 PDF（请确认没有仅修改后缀）");
                }
                yield DocumentFormat.PDF;
            }
            case "docx" -> {
                if (startsWith(content, OLE2_MAGIC)) {
                    throw DocumentParseException.invalid(
                            "文件是加密的 .docx 或旧版 .doc，请另存为 .docx 后重试");
                }
                if (!isDocx(content)) {
                    throw DocumentParseException.invalid(
                            "文件扩展名是 .docx，但内容不是有效的 Word 文档（请确认没有仅修改后缀）");
                }
                yield DocumentFormat.DOCX;
            }
            case "md", "markdown" -> {
                requireText(content, extension);
                yield DocumentFormat.MARKDOWN;
            }
            case "txt" -> {
                requireText(content, extension);
                yield DocumentFormat.TEXT;
            }
            case "png", "jpg", "jpeg", "bmp", "tiff", "tif" -> {
                String expected = ImageFormats.formatOfExtension(extension);
                String actual = ImageFormats.detect(content);
                if (actual == null) {
                    throw DocumentParseException.invalid(
                            "文件扩展名是 ." + extension + "，但内容不是有效的图片"
                                    + "（请确认没有仅修改后缀）");
                }
                if (!actual.equals(expected)) {
                    throw DocumentParseException.invalid(
                            "文件扩展名与内容不一致：." + extension + " 实际是 " + actual);
                }
                yield DocumentFormat.IMAGE;
            }
            default -> throw DocumentParseException.unsupported(
                    "不支持的文件类型 ." + extension + "，仅支持 " + allowedText);
        };
    }

    private String fromMediaType(String mediaType) {
        if (mediaType == null) {
            return "";
        }
        String type = mediaType.toLowerCase(Locale.ROOT).split(";")[0].trim();
        return switch (type) {
            case "text/markdown", "text/x-markdown" -> "md";
            case "text/plain" -> "txt";
            case "application/pdf" -> "pdf";
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx";
            case "image/png" -> "png";
            case "image/jpeg", "image/jpg" -> "jpg";
            case "image/bmp", "image/x-ms-bmp" -> "bmp";
            case "image/tiff" -> "tiff";
            default -> "";
        };
    }

    private void requireText(byte[] content, String extension) {
        if (containsPdfMagic(content) || startsWith(content, ZIP_MAGIC) || startsWith(content, OLE2_MAGIC)) {
            throw DocumentParseException.invalid("文件扩展名与内容不一致：." + extension);
        }
        // UTF-16 文本的高字节多为 0x00，不能按控制字符比例判定
        if (startsWith(content, 0xFF, 0xFE) || startsWith(content, 0xFE, 0xFF)) {
            return;
        }
        int control = 0;
        for (byte b : content) {
            if (b == 0) {
                throw DocumentParseException.invalid("文件包含二进制内容，不是文本文件");
            }
            int value = b & 0xFF;
            if (value < 0x20 && value != '\n' && value != '\r' && value != '\t') {
                control++;
            }
        }
        if (content.length > 0 && control * 100L / content.length > 5) {
            throw DocumentParseException.invalid("文件包含过多控制字符，不是文本文件");
        }
    }

    private boolean isDocx(byte[] content) {
        if (!startsWith(content, ZIP_MAGIC)) {
            return false;
        }
        Set<String> found = new HashSet<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry entry;
            int guard = 0;
            while ((entry = zip.getNextEntry()) != null && guard++ < 10_000) {
                found.add(entry.getName());
                if (found.containsAll(DOCX_REQUIRED_ENTRIES)) {
                    return true;
                }
            }
        } catch (IOException e) {
            return false;
        }
        return found.containsAll(DOCX_REQUIRED_ENTRIES);
    }

    private boolean containsPdfMagic(byte[] content) {
        int limit = Math.min(content.length, 1024);
        for (int i = 0; i + PDF_MAGIC.length <= limit; i++) {
            boolean matched = true;
            for (int j = 0; j < PDF_MAGIC.length; j++) {
                if (content[i + j] != PDF_MAGIC[j]) {
                    matched = false;
                    break;
                }
            }
            if (matched) {
                return true;
            }
        }
        return false;
    }

    private boolean startsWith(byte[] content, byte[] prefix) {
        if (content.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (content[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private boolean startsWith(byte[] content, int... prefix) {
        if (content.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((content[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}

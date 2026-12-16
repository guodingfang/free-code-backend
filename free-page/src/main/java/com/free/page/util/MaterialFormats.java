package com.free.page.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 物料文件的类型识别与校验。
 * <p>
 * 原则：图片/图标按**文件内容**识别（不信任扩展名和上传时的 Content-Type）；
 * JSON 必须能被 Jackson 解析；通用文件 {@code file} 原样保存，但永远以
 * {@code application/octet-stream} + {@code attachment} 下发，避免把 HTML/SVG 之类
 * 可执行内容当网页打开。
 */
public final class MaterialFormats {

    public static final String TYPE_IMAGE = "image";
    public static final String TYPE_ICON = "icon";
    public static final String TYPE_JSON = "json";
    public static final String TYPE_FILE = "file";

    public static final Set<String> TYPES = Set.of(TYPE_IMAGE, TYPE_ICON, TYPE_JSON, TYPE_FILE);

    public static final List<String> IMAGE_CONTENT_TYPES = List.of(
            "image/png", "image/jpeg", "image/gif", "image/webp", "image/bmp");
    public static final List<String> IMAGE_EXTENSIONS = List.of("png", "jpg", "jpeg", "gif", "webp", "bmp");

    public static final List<String> ICON_CONTENT_TYPES = List.of(
            "image/png", "image/jpeg", "image/gif", "image/webp", "image/bmp",
            "image/svg+xml", "image/x-icon");
    public static final List<String> ICON_EXTENSIONS = List.of(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico");

    public static final String JSON_CONTENT_TYPE = "application/json";
    public static final String FILE_CONTENT_TYPE = "application/octet-stream";

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private static final Set<String> BANNED_SVG_ELEMENTS = Set.of(
            "script", "foreignobject", "iframe", "object", "embed", "link", "meta", "base");

    private MaterialFormats() {
    }

    /** 一次上传校验后的结果。 */
    public record Inspection(String type, String contentType, Integer width, Integer height) {
    }

    /**
     * 规范化并校验物料类型；传空返回 {@code null}（由调用方按内容推断）。
     */
    public static String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String normalized = type.trim().toLowerCase(Locale.ROOT);
        if (!TYPES.contains(normalized)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "不支持的物料类型: " + type + "（可选 image / icon / json / file）");
        }
        return normalized;
    }

    /**
     * 根据请求类型与文件内容校验，并给出最终类型、MIME 与位图尺寸。
     *
     * @param requestedType 可为空；为空时按内容/扩展名推断
     */
    public static Inspection inspect(String requestedType, byte[] content,
                                     String filename, String contentTypeHint) {
        String type = normalizeType(requestedType);
        Raster raster = detectRaster(content);
        boolean svg = raster == null && looksLikeSvg(content);

        if (type == null) {
            if (raster != null) {
                type = raster == Raster.ICO ? TYPE_ICON : TYPE_IMAGE;
            } else if (svg) {
                type = TYPE_ICON;
            } else if (isJsonCandidate(filename, contentTypeHint)) {
                type = TYPE_JSON;
            } else {
                type = TYPE_FILE;
            }
        }

        return switch (type) {
            case TYPE_IMAGE -> {
                if (raster == null || raster == Raster.ICO) {
                    throw new BusinessException(ResultCode.PARAM_ERROR,
                            "image 类型仅支持 png / jpg / jpeg / gif / webp / bmp（按文件内容识别）");
                }
                int[] size = readDimensions(content);
                yield new Inspection(TYPE_IMAGE, raster.mime,
                        size == null ? null : size[0], size == null ? null : size[1]);
            }
            case TYPE_ICON -> {
                if (raster != null) {
                    int[] size = readDimensions(content);
                    yield new Inspection(TYPE_ICON, raster.mime,
                            size == null ? null : size[0], size == null ? null : size[1]);
                }
                if (svg) {
                    validateSvg(content);
                    yield new Inspection(TYPE_ICON, "image/svg+xml", null, null);
                }
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "icon 类型仅支持 png / jpg / jpeg / gif / webp / bmp / svg / ico");
            }
            case TYPE_JSON -> {
                validateJson(content);
                yield new Inspection(TYPE_JSON, JSON_CONTENT_TYPE, null, null);
            }
            case TYPE_FILE -> new Inspection(TYPE_FILE, FILE_CONTENT_TYPE, null, null);
            default -> throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的物料类型: " + type);
        };
    }

    public static boolean isContentTypeAllowedForType(String type, String contentType) {
        if (type == null || contentType == null) {
            return false;
        }
        return switch (type) {
            case TYPE_IMAGE -> IMAGE_CONTENT_TYPES.contains(contentType);
            case TYPE_ICON -> ICON_CONTENT_TYPES.contains(contentType);
            case TYPE_JSON -> JSON_CONTENT_TYPE.equals(contentType);
            case TYPE_FILE -> FILE_CONTENT_TYPE.equals(contentType);
            default -> false;
        };
    }

    public static String sha256Hex(byte[] content) {
        try {
            return HexFormatHolder.FORMAT.formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    public static String sanitizeFilename(String original) {
        if (original == null) {
            return "material";
        }
        String name = original.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("\\p{Cntrl}", "").trim();
        if (name.isEmpty()) {
            return "material";
        }
        if (name.length() > 200) {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 && name.length() - dot <= 16 ? name.substring(dot) : "";
            name = name.substring(0, 200 - ext.length()) + ext;
        }
        return name;
    }

    /** 默认物料名：原始文件名去扩展名，最长 100 字符。 */
    public static String defaultName(String filename) {
        String name = sanitizeFilename(filename);
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.trim();
        if (name.isEmpty()) {
            name = "未命名物料";
        }
        return name.length() > 100 ? name.substring(0, 100) : name;
    }

    private static boolean isJsonCandidate(String filename, String contentTypeHint) {
        String lowerName = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".json")) {
            return true;
        }
        return contentTypeHint != null
                && contentTypeHint.toLowerCase(Locale.ROOT).contains("json");
    }

    private static void validateJson(byte[] content) {
        try {
            JsonNode node = JSON.readTree(content);
            if (node == null || node.isMissingNode()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "JSON 文件内容为空");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "JSON 文件内容无法解析，请检查格式");
        }
    }

    private static boolean looksLikeSvg(byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8).stripLeading();
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1).stripLeading();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.startsWith("<svg") || (lower.startsWith("<?xml") && lower.contains("<svg"));
    }

    /**
     * 只接受纯 SVG：禁用 DOCTYPE/外部实体，拒绝脚本元素、事件属性和指向
     * javascript: / 外部的 href。注意 SVG 对外还会额外加 CSP sandbox。
     */
    private static void validateSvg(byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8);
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setNamespaceAware(true);
            Document document = factory.newDocumentBuilder()
                    .parse(new InputSource(new StringReader(text)));
            Element root = document.getDocumentElement();
            if (root == null || !"svg".equals(localName(root))) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "SVG 根节点必须是 <svg>");
            }
            NodeList all = document.getElementsByTagName("*");
            for (int i = 0; i < all.getLength(); i++) {
                Node node = all.item(i);
                if (!(node instanceof Element element)) {
                    continue;
                }
                String name = localName(element);
                if (BANNED_SVG_ELEMENTS.contains(name)) {
                    throw new BusinessException(ResultCode.PARAM_ERROR,
                            "SVG 包含不安全的元素: " + name);
                }
                NamedNodeMap attributes = element.getAttributes();
                for (int j = 0; j < attributes.getLength(); j++) {
                    Node attr = attributes.item(j);
                    String attrName = attr.getNodeName().toLowerCase(Locale.ROOT);
                    if (attrName.startsWith("on")) {
                        throw new BusinessException(ResultCode.PARAM_ERROR,
                                "SVG 不允许事件属性: " + attrName);
                    }
                    if (attrName.equals("href") || attrName.endsWith(":href")) {
                        String value = attr.getNodeValue() == null
                                ? "" : attr.getNodeValue().strip().toLowerCase(Locale.ROOT);
                        if (value.startsWith("javascript:") || value.startsWith("http:")
                                || value.startsWith("https:") || value.startsWith("//")
                                || value.startsWith("data:text") || value.startsWith("data:image/svg")) {
                            throw new BusinessException(ResultCode.PARAM_ERROR,
                                    "SVG 不允许外部或可执行链接: " + attrName);
                        }
                    }
                }
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "SVG 文件无法解析或包含不安全内容");
        }
    }

    private static String localName(Node node) {
        String name = node.getLocalName() != null ? node.getLocalName() : node.getNodeName();
        int colon = name.indexOf(':');
        return (colon >= 0 ? name.substring(colon + 1) : name).toLowerCase(Locale.ROOT);
    }

    private static Raster detectRaster(byte[] content) {
        if (content == null || content.length < 2) {
            return null;
        }
        if (startsWith(content, PNG_SIGNATURE)) {
            return Raster.PNG;
        }
        if (content.length >= 3 && (content[0] & 0xFF) == 0xFF
                && (content[1] & 0xFF) == 0xD8 && (content[2] & 0xFF) == 0xFF) {
            return Raster.JPEG;
        }
        if (startsWith(content, ascii("GIF87a")) || startsWith(content, ascii("GIF89a"))) {
            return Raster.GIF;
        }
        if (content.length >= 12 && startsWith(content, ascii("RIFF"))
                && matches(content, 8, ascii("WEBP"))) {
            return Raster.WEBP;
        }
        if (content[0] == 'B' && content[1] == 'M') {
            return Raster.BMP;
        }
        if (content.length >= 4 && content[0] == 0 && content[1] == 0
                && content[2] == 1 && content[3] == 0) {
            return Raster.ICO;
        }
        return null;
    }

    private static int[] readDimensions(byte[] content) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(content))) {
            if (input == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return new int[]{reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean startsWith(byte[] content, byte[] prefix) {
        return matches(content, 0, prefix);
    }

    private static boolean matches(byte[] content, int offset, byte[] expected) {
        if (content == null || content.length < offset + expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if (content[offset + i] != expected[i]) {
                return false;
            }
        }
        return true;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private enum Raster {
        PNG("image/png"),
        JPEG("image/jpeg"),
        GIF("image/gif"),
        WEBP("image/webp"),
        BMP("image/bmp"),
        ICO("image/x-icon");

        private final String mime;

        Raster(String mime) {
            this.mime = mime;
        }
    }

    private static final class HexFormatHolder {
        private static final java.util.HexFormat FORMAT = java.util.HexFormat.of();
    }
}

package com.free.knowledge.parser.support;

/**
 * 图片字节与扩展名的互相识别。
 * <p>
 * 只认「浏览器与手机截图最常用」的几种：png / jpeg / bmp / tiff。
 * 与 {@code DocumentTypeDetector} 共用同一份魔数判断，避免两处口径不一致。
 */
public final class ImageFormats {

    public static final String PNG = "png";
    public static final String JPEG = "jpeg";
    public static final String BMP = "bmp";
    public static final String TIFF = "tiff";

    private static final byte[] PNG_MAGIC = {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] BMP_MAGIC = {'B', 'M'};
    private static final byte[] TIFF_LE_MAGIC = {'I', 'I', 0x2A, 0x00};
    private static final byte[] TIFF_BE_MAGIC = {'M', 'M', 0x00, 0x2A};

    private ImageFormats() {
    }

    /** 扩展名是否为图片；入参不带点、小写 */
    public static boolean isImageExtension(String extension) {
        return formatOfExtension(extension) != null;
    }

    /** 扩展名对应的规范格式；非图片返回 null */
    public static String formatOfExtension(String extension) {
        if (extension == null || extension.isBlank()) {
            return null;
        }
        return switch (extension.toLowerCase(java.util.Locale.ROOT)) {
            case "png" -> PNG;
            case "jpg", "jpeg" -> JPEG;
            case "bmp" -> BMP;
            case "tiff", "tif" -> TIFF;
            default -> null;
        };
    }

    /** 按魔数识别格式；不是受支持的图片返回 null */
    public static String detect(byte[] content) {
        if (content == null || content.length < 4) {
            return null;
        }
        if (startsWith(content, PNG_MAGIC)) {
            return PNG;
        }
        if (startsWith(content, JPEG_MAGIC)) {
            return JPEG;
        }
        if (startsWith(content, BMP_MAGIC)) {
            return BMP;
        }
        if (startsWith(content, TIFF_LE_MAGIC) || startsWith(content, TIFF_BE_MAGIC)) {
            return TIFF;
        }
        return null;
    }

    private static boolean startsWith(byte[] content, byte[] prefix) {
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
}

package com.free.ai.support;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.util.Iterator;

/**
 * AI 参考图的格式识别与尺寸读取。
 * <p>
 * 只认 png / jpeg —— 这两种 ImageIO 能直接读宽高，webp 需要额外解码库，暂不引入。
 * 判断以魔数为准：浏览器上报的 Content-Type 可以被伪造，不能作为准入依据。
 */
public final class AiImageFormats {

    public static final String PNG = "png";
    public static final String JPEG = "jpeg";

    private static final byte[] PNG_MAGIC = {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};

    private AiImageFormats() {
    }

    /** 按魔数识别格式；不是 png/jpeg 返回 null */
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
        return null;
    }

    /** 格式对应的 MIME */
    public static String mimeType(String format) {
        return JPEG.equals(format) ? "image/jpeg" : "image/png";
    }

    /**
     * 只读图片头拿宽高，不完整解码（避免大图吃内存）。
     *
     * @return [width, height]；读不出来返回 null
     */
    public static int[] readSize(byte[] content) {
        if (content == null || content.length == 0) {
            return null;
        }
        try (ImageInputStream stream =
                     ImageIO.createImageInputStream(new ByteArrayInputStream(content))) {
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
                return new int[]{reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        } catch (Exception e) {
            return null;
        }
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

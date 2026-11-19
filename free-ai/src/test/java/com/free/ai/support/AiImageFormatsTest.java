package com.free.ai.support;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 图片格式识别：以魔数为准，不信任 Content-Type / 扩展名。
 */
class AiImageFormatsTest {

    @Test
    void detectsPngAndJpegByMagic() throws Exception {
        assertThat(AiImageFormats.detect(png(10, 10))).isEqualTo(AiImageFormats.PNG);
        assertThat(AiImageFormats.detect(jpeg(10, 10))).isEqualTo(AiImageFormats.JPEG);
    }

    @Test
    void rejectsUnsupportedFormats() {
        assertThat(AiImageFormats.detect("not an image".getBytes())).isNull();
        assertThat(AiImageFormats.detect(new byte[0])).isNull();
        assertThat(AiImageFormats.detect(null)).isNull();
        // webp 明确不支持：ImageIO 读不出宽高
        assertThat(AiImageFormats.detect("RIFF____WEBPVP8 ".getBytes())).isNull();
    }

    @Test
    void readsSizeWithoutFullDecode() throws Exception {
        int[] size = AiImageFormats.readSize(png(320, 180));

        assertThat(size).isNotNull();
        assertThat(size[0]).isEqualTo(320);
        assertThat(size[1]).isEqualTo(180);
    }

    @Test
    void unreadableContentReturnsNull() {
        assertThat(AiImageFormats.readSize("broken".getBytes())).isNull();
        assertThat(AiImageFormats.readSize(null)).isNull();
    }

    @Test
    void mapsFormatToMime() {
        assertThat(AiImageFormats.mimeType(AiImageFormats.PNG)).isEqualTo("image/png");
        assertThat(AiImageFormats.mimeType(AiImageFormats.JPEG)).isEqualTo("image/jpeg");
    }

    private byte[] png(int width, int height) throws Exception {
        return write("png", width, height);
    }

    private byte[] jpeg(int width, int height) throws Exception {
        return write("jpg", width, height);
    }

    private byte[] write(String format, int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, format, out);
            return out.toByteArray();
        }
    }
}

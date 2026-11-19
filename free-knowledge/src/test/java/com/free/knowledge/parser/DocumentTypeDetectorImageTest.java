package com.free.knowledge.parser;

import com.free.knowledge.config.KnowledgeProperties;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 图片格式判定：扩展名与魔数必须一致，不认识的一律 1001。
 */
class DocumentTypeDetectorImageTest {

    private static final byte[] PNG = concat(
            new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}, new byte[8]);
    private static final byte[] JPEG = concat(
            new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}, new byte[8]);
    private static final byte[] BMP = concat(new byte[]{'B', 'M'}, new byte[10]);
    private static final byte[] TIFF = concat(new byte[]{'I', 'I', 0x2A, 0x00}, new byte[8]);

    private final DocumentTypeDetector detector = new DocumentTypeDetector(new KnowledgeProperties());

    @Test
    void detectsImageByExtensionAndMagic() {
        assertThat(detector.detect(ParseInput.upload(PNG, "截图.png", "image/png")))
                .isEqualTo(DocumentFormat.IMAGE);
        assertThat(detector.detect(ParseInput.upload(JPEG, "photo.jpg", "image/jpeg")))
                .isEqualTo(DocumentFormat.IMAGE);
        assertThat(detector.detect(ParseInput.upload(JPEG, "photo.jpeg", null)))
                .isEqualTo(DocumentFormat.IMAGE);
        assertThat(detector.detect(ParseInput.upload(BMP, "shot.bmp", null)))
                .isEqualTo(DocumentFormat.IMAGE);
        assertThat(detector.detect(ParseInput.upload(TIFF, "scan.tiff", null)))
                .isEqualTo(DocumentFormat.IMAGE);
        assertThat(detector.detect(ParseInput.upload(TIFF, "scan.tif", null)))
                .isEqualTo(DocumentFormat.IMAGE);
    }

    @Test
    void detectsImageByMediaTypeWhenExtensionMissing() {
        assertThat(detector.detect(ParseInput.upload(PNG, "file", "image/png")))
                .isEqualTo(DocumentFormat.IMAGE);
    }

    @Test
    void rejectsExtensionThatDoesNotMatchContent() {
        assertThatThrownBy(() -> detector.detect(ParseInput.upload(PNG, "fake.jpg", "image/jpeg")))
                .isInstanceOfSatisfying(DocumentParseException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("不一致");
                });
    }

    @Test
    void rejectsNonImageContentNamedAsImage() {
        assertThatThrownBy(() -> detector.detect(ParseInput.upload(
                "not an image".getBytes(StandardCharsets.UTF_8), "a.png", "image/png")))
                .isInstanceOfSatisfying(DocumentParseException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("不是有效的图片");
                });
    }

    @Test
    void rejectsUnsupportedImageType() {
        assertThatThrownBy(() -> detector.detect(ParseInput.upload(
                "RIFF----WEBP".getBytes(StandardCharsets.UTF_8), "a.webp", "image/webp")))
                .isInstanceOfSatisfying(DocumentParseException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    @Test
    void imageExtensionsAreAllowedByDefault() {
        assertThat(new KnowledgeProperties().getUpload().getAllowedExtensions())
                .contains("png", "jpg", "jpeg", "bmp", "tiff", "tif");
    }

    private static byte[] concat(byte[] prefix, byte[] suffix) {
        byte[] merged = new byte[prefix.length + suffix.length];
        System.arraycopy(prefix, 0, merged, 0, prefix.length);
        System.arraycopy(suffix, 0, merged, prefix.length, suffix.length);
        return merged;
    }
}

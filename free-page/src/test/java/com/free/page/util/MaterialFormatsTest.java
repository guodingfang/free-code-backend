package com.free.page.util;

import com.free.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MaterialFormatsTest {

    @Test
    void detectsRasterImageFromMagicAndReadsDimensions() throws Exception {
        byte[] png = pngBytes(2, 3);

        MaterialFormats.Inspection image = MaterialFormats.inspect(null, png, "logo.png", "image/png");
        assertThat(image.type()).isEqualTo("image");
        assertThat(image.contentType()).isEqualTo("image/png");
        assertThat(image.width()).isEqualTo(2);
        assertThat(image.height()).isEqualTo(3);

        MaterialFormats.Inspection icon = MaterialFormats.inspect("icon", png, "logo.png", null);
        assertThat(icon.type()).isEqualTo("icon");
        assertThat(icon.contentType()).isEqualTo("image/png");
    }

    @Test
    void svgIsIconOnly() {
        byte[] svg = ("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"24\" height=\"24\">"
                + "<path d=\"M0 0h24v24H0z\"/></svg>").getBytes(StandardCharsets.UTF_8);

        MaterialFormats.Inspection icon = MaterialFormats.inspect(null, svg, "star.svg", "image/svg+xml");
        assertThat(icon.type()).isEqualTo("icon");
        assertThat(icon.contentType()).isEqualTo("image/svg+xml");

        assertThatThrownBy(() -> MaterialFormats.inspect("image", svg, "star.svg", null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("image 类型仅支持");
    }

    @Test
    void rejectsUnsafeSvg() {
        byte[] script = ("<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] event = ("<svg xmlns=\"http://www.w3.org/2000/svg\"><rect onload=\"alert(1)\"/></svg>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] external = ("<svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"https://evil/x.png\"/></svg>")
                .getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> MaterialFormats.inspect("icon", script, "a.svg", null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> MaterialFormats.inspect("icon", event, "a.svg", null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> MaterialFormats.inspect("icon", external, "a.svg", null))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void jsonRequiresValidJsonAndIsInferredFromExtension() {
        byte[] valid = "{\"brand\":\"free\",\"colors\":[\"#fff\"]}".getBytes(StandardCharsets.UTF_8);
        MaterialFormats.Inspection json = MaterialFormats.inspect(null, valid, "theme.json", "application/octet-stream");
        assertThat(json.type()).isEqualTo("json");
        assertThat(json.contentType()).isEqualTo("application/json");

        byte[] invalid = "not-json".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> MaterialFormats.inspect("json", invalid, "theme.json", null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("JSON");
    }

    @Test
    void unknownFileFallsBackToAttachedOctetStream() {
        byte[] pdf = "%PDF-1.4\n...".getBytes(StandardCharsets.UTF_8);
        MaterialFormats.Inspection file = MaterialFormats.inspect(null, pdf, "manual.pdf", "application/pdf");
        assertThat(file.type()).isEqualTo("file");
        assertThat(file.contentType()).isEqualTo("application/octet-stream");
    }

    @Test
    void typeCompatibilityIsCheckedForUpdate() {
        assertThat(MaterialFormats.isContentTypeAllowedForType("image", "image/png")).isTrue();
        assertThat(MaterialFormats.isContentTypeAllowedForType("icon", "image/svg+xml")).isTrue();
        assertThat(MaterialFormats.isContentTypeAllowedForType("image", "image/svg+xml")).isFalse();
        assertThat(MaterialFormats.isContentTypeAllowedForType("json", "application/json")).isTrue();
        assertThat(MaterialFormats.isContentTypeAllowedForType("file", "application/octet-stream")).isTrue();
    }

    @Test
    void filenameSanitizingAndHashing() {
        assertThat(MaterialFormats.sanitizeFilename("..\\secret/logo.png")).isEqualTo("logo.png");
        assertThat(MaterialFormats.sanitizeFilename(null)).isEqualTo("material");
        assertThat(MaterialFormats.defaultName("banner-2026.png")).isEqualTo("banner-2026");
        assertThat(MaterialFormats.sha256Hex("abc".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    private byte[] pngBytes(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}

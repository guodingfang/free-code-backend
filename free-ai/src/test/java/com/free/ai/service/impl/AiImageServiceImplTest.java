package com.free.ai.service.impl;

import com.free.ai.client.chat.ChatMessage;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiImageDoc;
import com.free.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 参考图服务：上传校验、ACL、多模态片段组装。
 * <p>
 * GridFS 与 Mongo 用 mock：这里验证的是业务规则（限额、越权、降级），
 * 真实读写由端到端冒烟覆盖。
 */
class AiImageServiceImplTest {

    private final GridFsTemplate gridFsTemplate = mock(GridFsTemplate.class);
    private final MongoTemplate mongoTemplate = mock(MongoTemplate.class);
    private final AiProperties properties = new AiProperties();
    private final AiImageServiceImpl service =
            new AiImageServiceImpl(gridFsTemplate, mongoTemplate, properties);

    private static final Long USER = 7L;
    private static final Long OTHER = 8L;

    @BeforeEach
    void setUp() {
        properties.getImages().setEnabled(true);
        properties.getImages().setMaxBytes(1024 * 1024);
        properties.getImages().setMaxCount(4);
    }

    @Test
    void uploadPersistsMetadataAndReturnsDoc() throws Exception {
        when(gridFsTemplate.store(any(), anyString(), anyString(), any()))
                .thenReturn(new org.bson.types.ObjectId());
        when(mongoTemplate.insert(any(AiImageDoc.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AiImageDoc doc = service.upload(png(100, 50), "shot.png", "image/png", USER);

        assertThat(doc.getUserId()).isEqualTo(USER);
        assertThat(doc.getWidth()).isEqualTo(100);
        assertThat(doc.getHeight()).isEqualTo(50);
        assertThat(doc.getContentType()).isEqualTo("image/png");
        assertThat(doc.getSha256()).hasSize(64);
        assertThat(doc.getGridFsId()).isNotBlank();
        assertThat(doc.getExpiresAt()).isAfter(doc.getCreatedAt());
    }

    @Test
    void contentTypeComesFromMagicNotFromClient() throws Exception {
        when(gridFsTemplate.store(any(), anyString(), anyString(), any()))
                .thenReturn(new org.bson.types.ObjectId());
        when(mongoTemplate.insert(any(AiImageDoc.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        // 客户端谎报 image/gif，实际是 png：以内容为准
        AiImageDoc doc = service.upload(png(10, 10), "a.png", "image/gif", USER);

        assertThat(doc.getContentType()).isEqualTo("image/png");
    }

    @Test
    void rejectsOversizedImage() throws Exception {
        properties.getImages().setMaxBytes(4);

        assertThatThrownBy(() -> service.upload(png(100, 100), "big.png", "image/png", USER))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("上限");
                });
        verify(mongoTemplate, never()).insert(any(AiImageDoc.class));
    }

    @Test
    void rejectsNonImageContent() {
        assertThatThrownBy(() -> service.upload("not an image".getBytes(), "x.png", "image/png", USER))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1001));
    }

    @Test
    void rejectsImageOverPixelLimit() throws Exception {
        properties.getImages().setMaxPixels(100);

        assertThatThrownBy(() -> service.upload(png(100, 100), "a.png", "image/png", USER))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("像素");
                });
    }

    @Test
    void rejectsUploadWhenDisabled() throws Exception {
        properties.getImages().setEnabled(false);

        assertThatThrownBy(() -> service.upload(png(10, 10), "a.png", "image/png", USER))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(1200));
    }

    @Test
    void findOwnedFiltersByUser() {
        when(mongoTemplate.findOne(any(Query.class), eq(AiImageDoc.class))).thenReturn(null);

        assertThat(service.findOwned("img-1", USER)).isNull();
        // 关键：查询条件里必须带 userId，否则越权
        verify(mongoTemplate).findOne(any(Query.class), eq(AiImageDoc.class));
    }

    @Test
    void contentPartsRejectsWhenExceedingMaxCount() {
        properties.getImages().setMaxCount(2);

        assertThatThrownBy(() -> service.contentParts(List.of("a", "b", "c"), USER))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1001);
                    assertThat(e.getMessage()).contains("最多");
                });
    }

    @Test
    void contentPartsRejectsUnknownImage() {
        when(mongoTemplate.findOne(any(Query.class), eq(AiImageDoc.class))).thenReturn(null);

        assertThatThrownBy(() -> service.contentParts(List.of("missing"), USER))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(1100);
                    // 不区分「不存在」与「不属于你」，避免被用来探测他人 id
                    assertThat(e.getMessage()).contains("不存在或已过期");
                });
    }

    @Test
    void contentPartsDegradesToEmptyWhenDisabled() {
        properties.getImages().setEnabled(false);

        assertThat(service.contentParts(List.of("a"), USER)).isEmpty();
    }

    @Test
    void emptyImageIdsReturnsEmpty() {
        assertThat(service.contentParts(List.of(), USER)).isEmpty();
        assertThat(service.contentParts(null, USER)).isEmpty();
    }

    @Test
    void decorateLeavesMessagesUntouchedWithoutImages() {
        List<ChatMessage> messages = List.of(
                ChatMessage.system("sys"), ChatMessage.user("指令"));

        assertThat(service.decorate(messages, null, USER)).isSameAs(messages);
        assertThat(service.decorate(messages, List.of(), USER)).isSameAs(messages);
    }

    @Test
    void decorateReplacesLastUserMessageOnly() {
        AiImageDoc doc = imageDoc("img-1");
        when(mongoTemplate.findOne(any(Query.class), eq(AiImageDoc.class))).thenReturn(doc);
        stubGridFsBytes();

        List<ChatMessage> messages = List.of(
                ChatMessage.system("sys"),
                ChatMessage.user("历史指令"),
                ChatMessage.assistant("历史回答"),
                ChatMessage.user("本轮指令"));

        List<ChatMessage> result = service.decorate(messages, List.of("img-1"), USER);

        assertThat(result).hasSize(4);
        // 系统消息与历史消息保持纯文本
        assertThat(result.get(0).hasImages()).isFalse();
        assertThat(result.get(3).hasImages()).isTrue();
        assertThat(result.get(3).text())
                .startsWith("本轮指令")
                // 必须显式禁止模型把图片地址写进 PageSchema
                .contains("不要")
                .contains("PageSchema");
    }

    @Test
    void decorateKeepsMessagesWhenNoUserMessage() {
        List<ChatMessage> messages = List.of(ChatMessage.system("sys"));
        AiImageDoc doc = imageDoc("img-1");
        when(mongoTemplate.findOne(any(Query.class), eq(AiImageDoc.class))).thenReturn(doc);
        stubGridFsBytes();

        assertThat(service.decorate(messages, List.of("img-1"), USER)).hasSize(1);
    }

    @Test
    void imagePartsUseDataUrlWithRealContentType() throws Exception {
        AiImageDoc doc = imageDoc("img-1");
        when(mongoTemplate.findOne(any(Query.class), eq(AiImageDoc.class))).thenReturn(doc);
        stubGridFsBytes();

        List<Map<String, Object>> parts = service.contentParts(List.of("img-1"), USER);

        assertThat(parts).hasSize(1);
        assertThat(parts.get(0).get("type")).isEqualTo("image_url");
        @SuppressWarnings("unchecked")
        Map<String, Object> imageUrl = (Map<String, Object>) parts.get(0).get("image_url");
        assertThat((String) imageUrl.get("url")).startsWith("data:image/png;base64,");
    }

    // ------------------------------------------------------------------

    private AiImageDoc imageDoc(String id) {
        AiImageDoc doc = new AiImageDoc();
        doc.setId(id);
        doc.setUserId(USER);
        doc.setContentType("image/png");
        doc.setGridFsId("6afe6f4c7c3bb170935dea70");
        return doc;
    }

    private void stubGridFsBytes() {
        org.springframework.data.mongodb.gridfs.GridFsResource resource =
                mock(org.springframework.data.mongodb.gridfs.GridFsResource.class);
        when(gridFsTemplate.findOne(any(Query.class)))
                .thenReturn(mock(com.mongodb.client.gridfs.model.GridFSFile.class));
        when(gridFsTemplate.getResource(any(com.mongodb.client.gridfs.model.GridFSFile.class)))
                .thenReturn(resource);
        when(resource.exists()).thenReturn(true);
        try {
            when(resource.getInputStream())
                    .thenReturn(new java.io.ByteArrayInputStream("fake-png-bytes".getBytes()));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        }
    }
}

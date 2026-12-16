package com.free.page.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.config.MaterialProperties;
import com.free.page.convert.MaterialConverter;
import com.free.page.mapper.PgMaterialMapper;
import com.free.page.model.dto.MaterialListDTO;
import com.free.page.model.dto.MaterialUpdateDTO;
import com.free.page.model.entity.PgMaterial;
import com.free.page.model.entity.PgMaterialSpace;
import com.free.page.model.vo.MaterialTagVO;
import com.free.page.model.vo.MaterialVO;
import com.free.page.service.impl.MaterialServiceImpl;
import com.mongodb.client.gridfs.model.GridFSFile;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.gridfs.GridFsResource;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MaterialServiceImplTest {

    @Mock
    private PgMaterialMapper mapper;

    @Mock
    private GridFsTemplate gridFsTemplate;

    @Mock
    private MaterialSpaceService spaceService;

    private MaterialProperties properties;
    private MaterialServiceImpl service;
    private final MaterialConverter converter = Mappers.getMapper(MaterialConverter.class);

    @BeforeEach
    void setUp() {
        properties = new MaterialProperties();
        service = new MaterialServiceImpl(mapper, gridFsTemplate, properties, converter, spaceService);
    }

    @Test
    void uploadImageStoresMetadataAndReturnsStableUrl() throws Exception {
        byte[] png = pngBytes(2, 3);
        when(spaceService.ensureDefaultSpace()).thenReturn(space(10L, "默认空间"));
        when(gridFsTemplate.store(any(java.io.InputStream.class), anyString(), anyString(), any(Document.class)))
                .thenReturn(new ObjectId());
        doAnswer(invocation -> {
            PgMaterial material = invocation.getArgument(0);
            material.setId(123L);
            return 1;
        }).when(mapper).insert(any(PgMaterial.class));

        MaterialVO vo = service.upload(png, "logo.png", "image/png", null, null, null,
                List.of(" 新能源 ", "#深色", "新能源", ""), 7L, "alice");

        assertThat(vo.getId()).isEqualTo("123");
        assertThat(vo.getName()).isEqualTo("logo");
        assertThat(vo.getType()).isEqualTo("image");
        assertThat(vo.getContentType()).isEqualTo("image/png");
        assertThat(vo.getWidth()).isEqualTo(2);
        assertThat(vo.getHeight()).isEqualTo(3);
        assertThat(vo.getUploaderId()).isEqualTo("7");
        assertThat(vo.getUrl()).startsWith("/api/materials/asset?key=");
        assertThat(vo.getSpaceId()).isEqualTo("10");
        assertThat(vo.getSpaceName()).isEqualTo("默认空间");
        assertThat(vo.getTags()).containsExactly("新能源", "深色");
    }

    @Test
    void uploadIntoExplicitSpaceChecksSpaceExists() throws Exception {
        byte[] png = pngBytes(2, 3);
        when(spaceService.requireActive(20L)).thenReturn(space(20L, "新能源项目"));
        when(gridFsTemplate.store(any(java.io.InputStream.class), anyString(), anyString(), any(Document.class)))
                .thenReturn(new ObjectId());
        doAnswer(invocation -> 1).when(mapper).insert(any(PgMaterial.class));

        MaterialVO vo = service.upload(png, "logo.png", "image/png", "Logo", "image", 20L,
                List.of(), 1L, "alice");

        assertThat(vo.getSpaceId()).isEqualTo("20");
        assertThat(vo.getSpaceName()).isEqualTo("新能源项目");
        assertThat(vo.getTags()).isEmpty();
        verify(spaceService, never()).ensureDefaultSpace();
    }

    @Test
    void uploadRequiresLoginAndEnabledFeature() {
        assertThatThrownBy(() -> service.upload(new byte[]{1}, "a.png", "image/png", null, "image",
                null, null, null, null))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1002);

        properties.setEnabled(false);
        assertThatThrownBy(() -> service.upload(new byte[]{1}, "a.png", "image/png", null, "image",
                null, null, 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1200);
    }

    @Test
    void uploadRejectsOversizedAndInvalidJsonAndInvalidTags() throws Exception {
        properties.setMaxBytes(10);
        byte[] png = pngBytes(2, 3);
        assertThatThrownBy(() -> service.upload(png, "logo.png", "image/png", null, "image",
                null, null, 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("超过上限");

        properties.setMaxBytes(1024);
        byte[] invalid = "not-json".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> service.upload(invalid, "theme.json", null, null, "json",
                null, null, 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("JSON");

        assertThatThrownBy(() -> service.upload(png, "logo.png", "image/png", null, "image",
                null, List.of("123456789012345678901"), 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("单个标签");
        assertThatThrownBy(() -> service.upload(png, "logo.png", "image/png", null, "image",
                null, List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11"), 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("最多");
    }

    @Test
    void genericFileIsAlwaysOctetStream() {
        byte[] json = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
        when(spaceService.ensureDefaultSpace()).thenReturn(space(10L, "默认空间"));
        when(gridFsTemplate.store(any(java.io.InputStream.class), anyString(), anyString(), any(Document.class)))
                .thenReturn(new ObjectId());
        doAnswer(invocation -> 1).when(mapper).insert(any(PgMaterial.class));

        MaterialVO vo = service.upload(json, "raw.json", "application/json", null, "file",
                null, null, 1L, "alice");

        assertThat(vo.getType()).isEqualTo("file");
        assertThat(vo.getContentType()).isEqualTo("application/octet-stream");
        verify(gridFsTemplate).store(any(java.io.InputStream.class), eq("raw.json"),
                eq("application/octet-stream"), any(Document.class));
    }

    @Test
    void listAndDetailExposeUrlSpaceAndTags() {
        PgMaterial material = sampleMaterial();
        Page<PgMaterial> page = new Page<>(1, 20);
        page.setRecords(List.of(material));
        page.setTotal(1);
        when(mapper.selectPage(ArgumentMatchers.<Page<PgMaterial>>any(), any())).thenReturn(page);
        when(mapper.selectById(1L)).thenReturn(material);
        when(spaceService.nameMap(any())).thenReturn(Map.of(10L, "默认空间"));

        MaterialListDTO dto = new MaterialListDTO();
        dto.setType("image");
        dto.setSpaceId(10L);
        dto.setTags(List.of("新能源", "#深色"));
        PageResult<MaterialVO> result = service.list(dto);
        MaterialVO detail = service.detail(1L);

        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getList()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getUrl()).isEqualTo("/api/materials/asset?key=material-key");
                    assertThat(item.getSpaceId()).isEqualTo("10");
                    assertThat(item.getSpaceName()).isEqualTo("默认空间");
                    assertThat(item.getTags()).containsExactly("新能源", "深色");
                });
        assertThat(detail.getUrl()).isEqualTo("/api/materials/asset?key=material-key");
        var config = service.config();
        assertThat(config.getTypes()).hasSize(4);
        assertThat(config.getMaxTags()).isEqualTo(10);
        assertThat(config.getMaxTagLength()).isEqualTo(20);
    }

    @Test
    void updateCanChangeNameTypeTagsAndSpace() {
        PgMaterial material = sampleMaterial();
        when(mapper.selectById(1L)).thenReturn(material);
        when(spaceService.requireActive(20L)).thenReturn(space(20L, "新能源项目"));
        when(spaceService.nameMap(any())).thenReturn(Map.of(20L, "新能源项目"));

        MaterialUpdateDTO dto = new MaterialUpdateDTO();
        dto.setId(1L);
        dto.setName("new-name");
        dto.setTags(List.of("深色", "#深色", "营销"));
        dto.setSpaceId(20L);

        MaterialVO updated = service.update(dto, 99L, "admin");

        assertThat(updated.getName()).isEqualTo("new-name");
        assertThat(updated.getTags()).containsExactly("深色", "营销");
        assertThat(updated.getSpaceId()).isEqualTo("20");
        assertThat(updated.getSpaceName()).isEqualTo("新能源项目");
        verify(mapper).updateById(material);
    }

    @Test
    void updateAndDeleteOnlyOwnerOrAdmin() {
        PgMaterial material = sampleMaterial();
        when(mapper.selectById(1L)).thenReturn(material);
        MaterialUpdateDTO dto = new MaterialUpdateDTO();
        dto.setId(1L);
        dto.setName("new-name");

        assertThatThrownBy(() -> service.update(dto, 2L, "bob"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1004);
        assertThatThrownBy(() -> service.delete(1L, 2L, "bob"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1004);

        when(spaceService.nameMap(any())).thenReturn(Map.of(10L, "默认空间"));
        MaterialVO updated = service.update(dto, 99L, "admin");
        assertThat(updated.getName()).isEqualTo("new-name");
        verify(mapper).updateById(material);

        service.delete(1L, 1L, "alice");
        verify(mapper).deleteById(1L);
        verify(gridFsTemplate, never()).delete(any(Query.class));
    }

    @Test
    void updateRejectsIncompatibleTypeAndUnknownSpace() {
        PgMaterial material = sampleMaterial();
        material.setContentType("image/svg+xml");
        material.setType("icon");
        when(mapper.selectById(1L)).thenReturn(material);

        MaterialUpdateDTO typeDto = new MaterialUpdateDTO();
        typeDto.setId(1L);
        typeDto.setType("image");
        assertThatThrownBy(() -> service.update(typeDto, 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不兼容");

        MaterialUpdateDTO spaceDto = new MaterialUpdateDTO();
        spaceDto.setId(1L);
        spaceDto.setSpaceId(999L);
        when(spaceService.requireActive(999L))
                .thenThrow(new BusinessException(com.free.common.constant.ResultCode.NOT_FOUND, "空间不存在"));
        assertThatThrownBy(() -> service.update(spaceDto, 1L, "alice"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1100);
    }

    @Test
    void tagsAggregatesCountsAcrossMaterials() {
        PgMaterial a = sampleMaterial();
        a.setTags(List.of("新能源", "深色"));
        PgMaterial b = sampleMaterial();
        b.setId(2L);
        b.setTags(List.of("新能源"));
        when(mapper.selectList(any())).thenReturn(List.of(a, b));

        List<MaterialTagVO> tags = service.tags(10L);

        assertThat(tags).extracting(MaterialTagVO::getTag).containsExactly("新能源", "深色");
        assertThat(tags.get(0).getCount()).isEqualTo(2);
        assertThat(tags.get(1).getCount()).isEqualTo(1);
    }

    @Test
    void assetLookupUsesKeyIncludingSoftDeletedAndReadsGridFs() throws Exception {
        PgMaterial material = sampleMaterial();
        material.setDeleted(1);
        when(mapper.selectByAssetKeyIncludingDeleted("material-key")).thenReturn(material);

        GridFSFile file = mock(GridFSFile.class);
        GridFsResource resource = mock(GridFsResource.class);
        when(gridFsTemplate.findOne(any(Query.class))).thenReturn(file);
        when(gridFsTemplate.getResource(file)).thenReturn(resource);
        when(resource.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));

        MaterialService.MaterialAsset asset = service.loadAsset("material-key");

        assertThat(asset.content()).containsExactly(1, 2, 3);
        assertThat(asset.contentType()).isEqualTo("image/png");
        assertThat(asset.filename()).isEqualTo("logo.png");
        assertThat(asset.type()).isEqualTo("image");
    }

    @Test
    void missingAssetIsNotFound() {
        when(mapper.selectByAssetKeyIncludingDeleted("missing")).thenReturn(null);
        assertThatThrownBy(() -> service.loadAsset("missing"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1100);
    }

    private PgMaterialSpace space(Long id, String name) {
        PgMaterialSpace space = new PgMaterialSpace();
        space.setId(id);
        space.setName(name);
        space.setCode("space_" + id);
        return space;
    }

    private PgMaterial sampleMaterial() {
        PgMaterial material = new PgMaterial();
        material.setId(1L);
        material.setName("logo");
        material.setType("image");
        material.setFilename("logo.png");
        material.setContentType("image/png");
        material.setSize(100L);
        material.setGridFsId(new ObjectId().toHexString());
        material.setAssetKey("material-key");
        material.setUploaderId(1L);
        material.setUploaderName("alice");
        material.setSpaceId(10L);
        material.setTags(List.of("新能源", "深色"));
        material.setDeleted(0);
        return material;
    }

    private byte[] pngBytes(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}

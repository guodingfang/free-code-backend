package com.free.page.controller;

import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import com.free.page.model.dto.MaterialListDTO;
import com.free.page.model.dto.MaterialUpdateDTO;
import com.free.page.model.vo.MaterialConfigVO;
import com.free.page.model.vo.MaterialTagVO;
import com.free.page.model.vo.MaterialVO;
import com.free.page.service.MaterialService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Tag(name = "物料管理", description = "图片 / 图标 / JSON / 通用文件物料的入库、筛选与组件引用 URL")
@RestController
@RequestMapping("/api/materials")
@RequiredArgsConstructor
public class MaterialController {

    private final MaterialService service;

    @Operation(summary = "物料列表", description = "分页查询物料，支持关键词、类型、空间与标签筛选（标签 AND 语义）；"
            + "返回的 url 可直接写入组件属性")
    @PostMapping("/list")
    public R<PageResult<MaterialVO>> list(@RequestBody MaterialListDTO dto) {
        return R.ok(service.list(dto));
    }

    @Operation(summary = "上传物料", description = "multipart/form-data：file 必填，name / type / spaceId / tags 可选；"
            + "type 不传时按文件内容推断（image / icon / json / file）；"
            + "spaceId 不传时进入默认空间；tags 可重复传参或逗号分隔")
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<MaterialVO> upload(@RequestParam("file") MultipartFile file,
                                @RequestParam(value = "name", required = false) String name,
                                @RequestParam(value = "type", required = false) String type,
                                @RequestParam(value = "spaceId", required = false) Long spaceId,
                                @RequestParam(value = "tags", required = false) List<String> tags) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "文件内容为空");
        }
        try {
            return R.ok(service.upload(file.getBytes(), file.getOriginalFilename(),
                    file.getContentType(), name, type, spaceId, tags,
                    UserContext.getUserId(), UserContext.getUsername()));
        } catch (IOException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "读取上传文件失败");
        }
    }

    @Operation(summary = "物料详情", description = "根据 ID 查询物料元数据与可访问 URL")
    @GetMapping("/detail")
    public R<MaterialVO> detail(@RequestParam Long id) {
        return R.ok(service.detail(id));
    }

    @Operation(summary = "更新物料", description = "修改展示名称、类型、标签或所属空间（类型必须与文件内容兼容；"
            + "tags 传空数组清空标签，不传不修改）")
    @PostMapping("/update")
    public R<MaterialVO> update(@Valid @RequestBody MaterialUpdateDTO dto) {
        return R.ok(service.update(dto, UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "标签聚合", description = "按空间（不传=全部空间）统计每个标签的有效物料数量，按数量倒序，供筛选与自动补全")
    @GetMapping("/tags")
    public R<List<MaterialTagVO>> tags(@RequestParam(required = false) Long spaceId) {
        return R.ok(service.tags(spaceId));
    }

    @Operation(summary = "删除物料", description = "软删除物料库记录；已生成的资源 URL 仍可访问，避免已发布页面裂图")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        service.delete(dto.getId(), UserContext.getUserId(), UserContext.getUsername());
        return R.ok();
    }

    @Operation(summary = "物料功能配置", description = "返回大小上限与各类型接受的 MIME / 扩展名，供前端上传前预校验")
    @GetMapping("/config")
    public R<MaterialConfigVO> config() {
        return R.ok(service.config());
    }

    /**
     * 物料静态资源（网关白名单匿名可读，路径精确匹配 /api/materials/asset）。
     * <p>
     * 用随机 assetKey 而非雪花 ID，避免被枚举；返回内容以入库时按文件内容识别出的
     * MIME 为准，通用文件强制 attachment + octet-stream，SVG 额外加 CSP sandbox。
     */
    @Operation(summary = "读取物料资源", description = "二进制响应，不走 R 信封；支持浏览器 <img src> 直接加载")
    @GetMapping("/asset")
    public ResponseEntity<byte[]> asset(@RequestParam("key") String key) {
        MaterialService.MaterialAsset asset = service.loadAsset(key);
        HttpHeaders headers = new HttpHeaders();
        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(asset.contentType());
        } catch (Exception e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        headers.setContentType(mediaType);
        headers.setContentLength(asset.content().length);
        headers.setCacheControl("public, max-age=31536000, immutable");
        headers.set("X-Content-Type-Options", "nosniff");
        ContentDisposition disposition = "file".equals(asset.type())
                ? ContentDisposition.attachment().filename(asset.filename(), StandardCharsets.UTF_8).build()
                : ContentDisposition.inline().filename(asset.filename(), StandardCharsets.UTF_8).build();
        headers.setContentDisposition(disposition);
        if ("image/svg+xml".equals(asset.contentType())) {
            headers.set("Content-Security-Policy",
                    "default-src 'none'; img-src 'self' data:; style-src 'unsafe-inline'; sandbox");
        }
        return new ResponseEntity<>(asset.content(), headers, HttpStatus.OK);
    }
}

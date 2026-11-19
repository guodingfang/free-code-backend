package com.free.ai.controller;

import com.free.ai.model.document.AiImageDoc;
import com.free.ai.model.vo.AiImageVO;
import com.free.ai.service.AiImageService;
import com.free.common.constant.ResultCode;
import com.free.common.core.R;
import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * AI 参考图：上传后拿到 {@code imageId}，再在生成/修改请求的 {@code imageIds} 里引用。
 * <p>
 * ⚠️ 这些图是**给模型看的输入**，不是物料库素材：7 天过期、仅本人可见、绝不写进 PageSchema。
 */
@Tag(name = "AI 参考图", description = "上传截图/原型图作为生成页面的输入（临时素材，7 天过期）")
@RestController
@RequestMapping("/api/ai/images")
@RequiredArgsConstructor
public class AiImageController {

    private final AiImageService aiImageService;

    @Operation(summary = "上传参考图",
            description = "multipart，part 名 file。仅支持 png/jpeg（按文件内容判断）；"
                    + "返回 imageId，后续在 chat/stream、page/generate、page/plan 的 imageIds 里使用")
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<AiImageVO> upload(@RequestParam("file") MultipartFile file) {
        Long userId = currentUserId();
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "上传文件不能为空");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "读取上传文件失败");
        }
        AiImageDoc doc = aiImageService.upload(bytes, file.getOriginalFilename(),
                file.getContentType(), userId);
        return R.ok(toVO(doc));
    }

    @Operation(summary = "读取参考图",
            description = "返回图片二进制（image/png 或 image/jpeg），供前端显示缩略图；"
                    + "id 走 query。不属于当前用户或已过期返回 1100。这是二进制接口，不走统一 R 信封")
    @GetMapping("/raw")
    public ResponseEntity<byte[]> raw(@RequestParam String id) {
        Long userId = currentUserId();
        AiImageDoc doc = aiImageService.findOwned(id, userId);
        if (doc == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "图片不存在或已过期");
        }
        byte[] bytes = aiImageService.loadBytes(id, userId);
        if (bytes == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "图片内容已丢失，请重新上传");
        }
        MediaType mediaType = "image/jpeg".equals(doc.getContentType())
                ? MediaType.IMAGE_JPEG
                : MediaType.IMAGE_PNG;
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header("Content-Disposition", "inline; filename=\"" + doc.getFilename() + "\"")
                .body(bytes);
    }

    @Operation(summary = "参考图元数据",
            description = "返回尺寸、大小、过期时间，不含二进制；用于前端校验图片是否仍可用")
    @GetMapping("/detail")
    public R<AiImageVO> detail(@RequestParam String id) {
        Long userId = currentUserId();
        AiImageDoc doc = aiImageService.findOwned(id, userId);
        if (doc == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "图片不存在或已过期");
        }
        return R.ok(toVO(doc));
    }

    private AiImageVO toVO(AiImageDoc doc) {
        AiImageVO vo = new AiImageVO();
        vo.setImageId(doc.getId());
        vo.setFilename(doc.getFilename());
        vo.setContentType(doc.getContentType());
        vo.setSize(doc.getSize());
        vo.setWidth(doc.getWidth());
        vo.setHeight(doc.getHeight());
        vo.setExpiresAt(doc.getExpiresAt());
        return vo;
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "未认证");
        }
        return userId;
    }
}

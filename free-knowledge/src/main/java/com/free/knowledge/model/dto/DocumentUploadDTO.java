package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 文件上传的表单字段（file 单独用 MultipartFile 接收）。
 */
@Data
@Schema(description = "文档上传参数")
public class DocumentUploadDTO {

    @Schema(description = "追加版本到已有文档；为空表示新建")
    private Long documentId;

    @Schema(description = "标题；缺省依次取解析器标题、文件名、已有文档标题")
    private String title;

    private Long moduleId;

    private String docType;

    @Schema(description = "标签，可重复 part 或逗号分隔")
    private List<String> tags;

    private String sensitivity;

    @Schema(description = "OCR 模式：auto（默认，文本层为空才 OCR）/ force（跳过文本层强制 OCR）/ off")
    private String ocr;

    @Schema(description = "true 时强制走异步 OCR 任务（返回 taskId，正文稍后补齐）；"
            + "缺省按页数阈值自动判断")
    private Boolean async;
}

package com.free.knowledge.service;

import com.free.knowledge.client.confluence.ConfluenceClient;
import com.free.knowledge.client.yuque.YuqueClient;
import com.free.knowledge.model.dto.ConfluenceImportDTO;
import com.free.knowledge.model.dto.DocumentUploadDTO;
import com.free.knowledge.model.vo.ConfluenceStatusVO;
import com.free.knowledge.model.vo.ImportResultVO;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

public interface DocumentSourceService {

    /** 上传并解析文件，转换后的 Markdown 走统一入库链路 */
    ImportResultVO upload(MultipartFile file, DocumentUploadDTO dto, Long userId, String username);

    /** Confluence 单页导入：按 pageId upsert 文档 */
    ImportResultVO importConfluencePage(ConfluenceImportDTO dto, Long userId, String username);

    /** 把已拉取的 Confluence 页面转换并入库（空间同步复用） */
    ImportResultVO importConfluencePage(ConfluenceClient.ConfluencePage page, Long moduleId,
                                        String docType, List<String> tags, String sensitivity,
                                        boolean recordJob, Long userId, String username);

    /** 只读探测 Confluence 是否可用（不发起上游请求，不返回 token） */
    ConfluenceStatusVO confluenceStatus();

    /**
     * 语雀单篇导入：按 sourceRef=docId upsert 文档。
     * <p>
     * {@code markdown} 是语雀 /markdown 接口的原始返回，由实现负责归一化
     * （剥离内联 HTML），保证 contentHash 基于清洗后的正文。
     */
    ImportResultVO importYuqueDoc(YuqueClient.DocSummary doc, String namespace, String markdown,
                                  Long moduleId, String docType, List<String> tags,
                                  String sensitivity, boolean recordJob,
                                  Long userId, String username);
}

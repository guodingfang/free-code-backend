package com.free.knowledge.service;

import com.free.common.core.PageResult;
import com.free.knowledge.model.command.DocumentImportCommand;
import com.free.knowledge.model.command.DocumentStagingCommand;
import com.free.knowledge.model.command.OcrVersionMeta;
import com.free.knowledge.model.dto.DocumentChunkListDTO;
import com.free.knowledge.model.dto.DocumentImportDTO;
import com.free.knowledge.model.dto.DocumentListDTO;
import com.free.knowledge.model.dto.DocumentReindexDTO;
import com.free.knowledge.model.dto.DocumentUpdateDTO;
import com.free.knowledge.model.dto.DocumentVersionListDTO;
import com.free.knowledge.model.vo.ChunkVO;
import com.free.knowledge.model.vo.DocumentContentVO;
import com.free.knowledge.model.vo.DocumentDetailVO;
import com.free.knowledge.model.vo.DocumentVO;
import com.free.knowledge.model.vo.DocumentVersionVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.ReindexResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;

import java.util.Collection;
import java.util.List;

public interface DocumentService {

    PageResult<DocumentVO> list(DocumentListDTO dto);

    ImportResultVO importDocument(DocumentImportDTO dto, Long userId, String username);

    /** 上传 / Confluence 等入口：入参已是规范 Markdown */
    ImportResultVO importMarkdown(DocumentImportCommand command, Long userId, String username);

    /**
     * 创建暂存文档（status=draft、currentVersion=0），供异步 OCR 使用。
     * <p>
     * 只落元数据，不落正文；正文由后续 {@link #importMarkdown} 以追加版本的方式补齐，
     * 成功后文档自动转为 active。
     */
    Long createStaging(DocumentStagingCommand command, Long userId, String username);

    /**
     * 补写某个版本的 OCR 元数据（页数 + 原件定位）。幂等：重复写以最后一次为准。
     */
    void attachOcrMeta(Long documentId, Integer version, OcrVersionMeta meta);

    /**
     * 取某版本的原件定位信息；非 OCR 文档（没有原件）返回空。
     */
    java.util.Optional<OcrOriginalRef> findOriginal(Long documentId, Integer version);

    /**
     * 原件引用。
     *
     * @param ref       GridFS id
     * @param pageCount 页数（PDF 页数 / 单图 1）
     * @param fileName  原始文件名（用于判断是否 PDF）
     */
    record OcrOriginalRef(String ref, Integer pageCount, String fileName) {
    }

    /** 轻量读取标题（上传时缺省标题回退用） */
    String getTitle(Long id);

    /** 按来源定位查已有文档；不存在返回 null */
    SourceDocumentRef findSource(String sourceType, String sourceRef);

    /** 某来源空间下的全部文档（Confluence 归档判定用） */
    List<SourceDocumentRef> listSources(String sourceType, String sourceSpace);

    /** 把该空间下不在 keepDocumentIds 内的文档置为 archived，返回受影响行数 */
    int archiveDocumentsExcept(String sourceType, String sourceSpace,
                               Collection<Long> keepDocumentIds);

    /** 把已归档文档恢复为 active（仅在确实由 archived 变更时返回 true） */
    boolean reactivate(Long id);

    DocumentDetailVO detail(Long id);

    /** 原文（规范 Markdown）；version 缺省为当前版本 */
    DocumentContentVO content(Long id, Integer version);

    /** 切块分页；version 缺省为当前版本 */
    PageResult<ChunkVO> listChunks(DocumentChunkListDTO dto);

    /** 版本分页，按版本号倒序 */
    PageResult<DocumentVersionVO> listVersions(DocumentVersionListDTO dto);

    DocumentVO update(DocumentUpdateDTO dto);

    void delete(Long id);

    ReindexResultVO reindex(DocumentReindexDTO dto, Long userId, String username);
}

package com.free.knowledge.service;

import com.free.common.core.PageResult;
import com.free.knowledge.model.dto.DocumentChunkListDTO;
import com.free.knowledge.model.dto.DocumentImportDTO;
import com.free.knowledge.model.dto.DocumentListDTO;
import com.free.knowledge.model.dto.DocumentReindexDTO;
import com.free.knowledge.model.dto.DocumentUpdateDTO;
import com.free.knowledge.model.dto.DocumentVersionListDTO;
import com.free.knowledge.model.vo.ChunkVO;
import com.free.knowledge.model.vo.DocumentDetailVO;
import com.free.knowledge.model.vo.DocumentVO;
import com.free.knowledge.model.vo.DocumentVersionVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.ReindexResultVO;

public interface DocumentService {

    PageResult<DocumentVO> list(DocumentListDTO dto);

    ImportResultVO importDocument(DocumentImportDTO dto, Long userId, String username);

    DocumentDetailVO detail(Long id);

    /** 切块分页；version 缺省为当前版本 */
    PageResult<ChunkVO> listChunks(DocumentChunkListDTO dto);

    /** 版本分页，按版本号倒序 */
    PageResult<DocumentVersionVO> listVersions(DocumentVersionListDTO dto);

    DocumentVO update(DocumentUpdateDTO dto);

    void delete(Long id);

    ReindexResultVO reindex(DocumentReindexDTO dto, Long userId, String username);
}

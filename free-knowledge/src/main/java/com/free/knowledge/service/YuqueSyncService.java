package com.free.knowledge.service;

import com.free.knowledge.model.dto.YuqueImportDTO;
import com.free.knowledge.model.dto.YuqueSyncDTO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.YuqueStatusVO;
import com.free.knowledge.model.vo.YuqueSyncResultVO;

public interface YuqueSyncService {

    /**
     * 同步语雀知识库（或其中一棵 TITLE 子树）到知识库文档。
     * <p>
     * 逐篇独立事务；语雀 {@code content_updated_at} 未变时跳过正文拉取。
     * 只有「完整同步」（未截断、无失败、从 start=0 开始）且 {@code archiveMissing=true}
     * 时才归档本次未出现的文档。
     */
    YuqueSyncResultVO sync(YuqueSyncDTO dto, Long userId, String username);

    /**
     * 单篇导入：按 slug 或 docId 定位，拉正文、归一化后入库。
     * 已存在时按 {@code sourceRef=docId} 更新；内容未变返回 unchanged。
     */
    ImportResultVO importOne(YuqueImportDTO dto, Long userId, String username);

    /** 只读探测语雀是否可用（不发起上游请求，不返回 Cookie） */
    YuqueStatusVO status();
}

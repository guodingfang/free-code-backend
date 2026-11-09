package com.free.knowledge.service;

import com.free.knowledge.model.dto.ConfluenceSyncDTO;
import com.free.knowledge.model.vo.ConfluenceSyncResultVO;

public interface ConfluenceSyncService {

    /** 按空间批量同步页面；逐页独立事务，单页失败默认不影响整批 */
    ConfluenceSyncResultVO sync(ConfluenceSyncDTO dto, Long userId, String username);
}

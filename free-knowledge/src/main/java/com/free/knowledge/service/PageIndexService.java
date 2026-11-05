package com.free.knowledge.service;

import com.free.common.core.PageResult;
import com.free.knowledge.model.dto.PageIndexListDTO;
import com.free.knowledge.model.dto.PageIndexRebuildDTO;
import com.free.knowledge.model.vo.PageIndexRebuildResultVO;
import com.free.knowledge.model.vo.PageIndexVO;

public interface PageIndexService {

    PageResult<PageIndexVO> list(PageIndexListDTO dto);

    PageIndexVO detail(Long pageId);

    PageIndexRebuildResultVO rebuild(PageIndexRebuildDTO dto, Long userId, String username);
}

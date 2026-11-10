package com.free.knowledge.service;

import com.free.knowledge.model.dto.PageReferenceQueryDTO;
import com.free.knowledge.model.vo.PageReferenceVO;

import java.util.List;

public interface PageReferenceService {

    /** 按模块 / 关键词取已发布页面的紧凑参考；结果已脱敏、限流 */
    List<PageReferenceVO> reference(PageReferenceQueryDTO dto);
}

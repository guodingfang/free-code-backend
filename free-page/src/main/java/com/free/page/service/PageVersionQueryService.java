package com.free.page.service;

import com.free.page.model.vo.PageVersionVO;

import java.util.List;

/**
 * 页面版本列表查询。
 */
public interface PageVersionQueryService {

    List<PageVersionVO> versions(Long pageId);
}

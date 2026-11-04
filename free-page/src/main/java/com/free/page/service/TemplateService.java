package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.TemplateCreateDTO;
import com.free.page.model.vo.TemplateVO;
import com.free.page.model.vo.PageMetaVO;

public interface TemplateService {

    PageResult<TemplateVO> list(Integer page, Integer pageSize, String keyword);

    TemplateVO create(TemplateCreateDTO dto, Long authorId, String author);

    TemplateVO getById(Long id);

    TemplateVO update(Long id, TemplateCreateDTO dto);

    void delete(Long id);

    PageMetaVO createPage(Long id, String name, Long authorId, String author);
}

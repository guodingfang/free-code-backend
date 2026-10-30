package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.ComponentCreateDTO;
import com.free.page.model.entity.PgComponent;

public interface ComponentService {

    PageResult<PgComponent> list(Integer page, Integer pageSize, String keyword, Long moduleId,
                                 String status, Integer includeContent);

    PgComponent create(ComponentCreateDTO dto);

    PgComponent getById(Long id);

    PgComponent update(Long id, ComponentCreateDTO dto);

    void delete(Long id);
}

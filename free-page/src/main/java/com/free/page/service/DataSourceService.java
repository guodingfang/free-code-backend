package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.DataSourceCreateDTO;
import com.free.page.model.dto.DataSourceUpdateDTO;
import com.free.page.model.entity.PgDataSource;

public interface DataSourceService {

    PageResult<PgDataSource> list(Integer page, Integer pageSize, String keyword, Long moduleId);

    PgDataSource create(DataSourceCreateDTO dto);

    PgDataSource getById(Long id);

    PgDataSource update(DataSourceUpdateDTO dto);

    void delete(Long id);
}

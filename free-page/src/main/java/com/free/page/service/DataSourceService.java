package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.DataSourceCreateDTO;
import com.free.page.model.dto.DataSourceUpdateDTO;
import com.free.page.model.vo.DataSourceVO;

import java.util.List;

public interface DataSourceService {

    PageResult<DataSourceVO> list(Integer page, Integer pageSize, String keyword, Long moduleId, List<Long> moduleIds);

    DataSourceVO create(DataSourceCreateDTO dto);

    DataSourceVO getById(Long id);

    DataSourceVO update(DataSourceUpdateDTO dto);

    void delete(Long id);
}

package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.DictCreateDTO;
import com.free.page.model.dto.DictUpdateDTO;
import com.free.page.model.entity.PgDict;

public interface DictService {

    PageResult<PgDict> list(Integer page, Integer pageSize, String keyword, Long moduleId);

    PgDict create(DictCreateDTO dto);

    PgDict getById(Long id);

    PgDict update(DictUpdateDTO dto);

    void delete(Long id);
}

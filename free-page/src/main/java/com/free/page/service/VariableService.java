package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.VariableCreateDTO;
import com.free.page.model.dto.VariableUpdateDTO;
import com.free.page.model.entity.PgVariable;

public interface VariableService {

    PageResult<PgVariable> list(Integer page, Integer pageSize, String keyword, Long moduleId);

    PgVariable create(VariableCreateDTO dto);

    PgVariable getById(Long id);

    PgVariable update(VariableUpdateDTO dto);

    void delete(Long id);
}

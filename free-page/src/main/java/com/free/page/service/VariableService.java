package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.VariableCreateDTO;
import com.free.page.model.dto.VariableUpdateDTO;
import com.free.page.model.vo.VariableVO;

import java.util.List;

public interface VariableService {

    PageResult<VariableVO> list(Integer page, Integer pageSize, String keyword, Long moduleId, List<Long> moduleIds);

    VariableVO create(VariableCreateDTO dto);

    VariableVO getById(Long id);

    VariableVO update(VariableUpdateDTO dto);

    void delete(Long id);
}

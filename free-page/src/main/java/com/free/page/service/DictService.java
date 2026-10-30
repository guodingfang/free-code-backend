package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.DictCreateDTO;
import com.free.page.model.dto.DictUpdateDTO;
import com.free.page.model.vo.DictVO;

import java.util.List;

public interface DictService {

    PageResult<DictVO> list(Integer page, Integer pageSize, String keyword, Long moduleId,
                            List<Long> moduleIds, String dictType);

    DictVO create(DictCreateDTO dto);

    DictVO getById(Long id);

    DictVO update(DictUpdateDTO dto);

    void delete(Long id);
}

package com.free.page.service;

import com.free.page.model.dto.ModuleCreateDTO;
import com.free.page.model.vo.ModuleVO;

import java.util.List;

public interface ModuleService {

    List<ModuleVO> list();

    ModuleVO create(ModuleCreateDTO dto);

    ModuleVO getById(Long id);

    ModuleVO update(Long id, ModuleCreateDTO dto);

    void delete(Long id);
}

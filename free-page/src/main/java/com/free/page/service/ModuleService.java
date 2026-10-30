package com.free.page.service;

import com.free.page.model.dto.ModuleCreateDTO;
import com.free.page.model.vo.ModuleVO;

import java.util.List;

public interface ModuleService {

    List<ModuleVO> list();

    ModuleVO create(ModuleCreateDTO dto);

    ModuleVO getById(Long id);

    /**
     * 按 id 查询模块，不存在（含已逻辑删除）时返回 null。
     * 供聚合读接口使用，避免用异常表达「无模块」。
     */
    ModuleVO getByIdOrNull(Long id);

    ModuleVO update(Long id, ModuleCreateDTO dto);

    void delete(Long id);
}

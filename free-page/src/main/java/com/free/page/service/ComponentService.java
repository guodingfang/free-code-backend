package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.ComponentCreateDTO;
import com.free.page.model.dto.ComponentImportDTO;
import com.free.page.model.entity.PgComponent;
import com.free.page.model.vo.ComponentImportResultVO;

public interface ComponentService {

    PageResult<PgComponent> list(Integer page, Integer pageSize, String keyword, String type,
                                 String groupName, String status, Integer includeContent,
                                 Integer includeSchema);

    /** 按 code upsert 批量导入组件，返回新建/更新计数 */
    ComponentImportResultVO importComponents(ComponentImportDTO dto, Long authorId, String author);

    PgComponent create(ComponentCreateDTO dto, Long authorId, String author);

    PgComponent getById(Long id);

    PgComponent update(Long id, ComponentCreateDTO dto);

    void delete(Long id);
}

package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.ComponentCreateDTO;
import com.free.page.model.dto.ComponentImportDTO;
import com.free.page.model.entity.PgComponent;
import com.free.page.model.vo.ComponentCatalogVO;
import com.free.page.model.vo.ComponentImportResultVO;

import java.util.List;

public interface ComponentService {

    PageResult<PgComponent> list(Integer page, Integer pageSize, String keyword, String type,
                                 String groupName, String status, Integer includeContent,
                                 Integer includeSchema);

    /**
     * 组件精简目录（只含已启用组件）。
     *
     * @param moduleId   预留参数：组件当前不按模块隔离，传了也不参与过滤
     * @param withSchema 1 时附带 system/business 的描述符
     */
    List<ComponentCatalogVO> catalog(Long moduleId, Integer withSchema);

    /** 按 code upsert 批量导入组件，返回新建/更新计数 */
    ComponentImportResultVO importComponents(ComponentImportDTO dto, Long authorId, String author);

    PgComponent create(ComponentCreateDTO dto, Long authorId, String author);

    PgComponent getById(Long id);

    PgComponent update(Long id, ComponentCreateDTO dto);

    void delete(Long id);
}

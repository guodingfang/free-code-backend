package com.free.page.service;

import com.free.page.model.dto.MaterialSpaceCreateDTO;
import com.free.page.model.dto.MaterialSpaceListDTO;
import com.free.page.model.dto.MaterialSpaceUpdateDTO;
import com.free.page.model.entity.PgMaterialSpace;
import com.free.page.model.vo.MaterialSpaceVO;

import java.util.Collection;
import java.util.List;
import java.util.Map;

public interface MaterialSpaceService {

    List<MaterialSpaceVO> list(MaterialSpaceListDTO dto);

    MaterialSpaceVO detail(Long id);

    MaterialSpaceVO create(MaterialSpaceCreateDTO dto, Long userId, String username);

    MaterialSpaceVO update(MaterialSpaceUpdateDTO dto, Long userId, String username);

    /** 删除空间：仅所有者或 admin；默认空间不可删；空间下仍有物料时返回 1102。 */
    void delete(Long id, Long userId, String username);

    /** 获取默认空间；不存在则创建，并把历史 space_id=0 的物料回填到默认空间。 */
    PgMaterialSpace ensureDefaultSpace();

    /** 校验空间存在且未删除（否则 1100）。 */
    PgMaterialSpace requireActive(Long id);

    /** 批量解析空间名称；已删除/不存在的不在结果中。 */
    Map<Long, String> nameMap(Collection<Long> ids);

    /** 模块可用的空间：绑定到该模块的空间 + 默认共享空间。 */
    List<Long> idsForModule(Long moduleId);
}

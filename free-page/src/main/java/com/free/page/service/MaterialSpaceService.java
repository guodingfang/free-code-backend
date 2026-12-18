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

    /** 绑定到该模块的空间 id（不含默认空间；已删除的不算）。 */
    List<Long> idsForModule(Long moduleId);

    /**
     * 绑定到该模块的空间 id（字符串形式，按 sort / createdAt 排序）；供模块详情
     * {@code materialSpaceIds} 使用，不含默认空间。
     */
    List<String> spaceIdsForModule(Long moduleId);

    /**
     * 全量替换某模块关联的物料空间（原子）。
     * <p>
     * 一个空间只属于一个模块（单值 {@code module_id}），所以把其它模块的空间拉进本模块
     * 即「改绑」；不在目标列表里、原本属于本模块的空间会被解除绑定。
     * 默认空间不可关联（1200）；空间不存在 / 已删除 → 1001。
     *
     * @param spaceIds 目标空间 id；空列表表示解除该模块的全部关联
     * @return 保存后的空间 id（字符串，与入参去重后的顺序一致）
     */
    List<String> setSpaceIdsForModule(Long moduleId, List<Long> spaceIds);
}

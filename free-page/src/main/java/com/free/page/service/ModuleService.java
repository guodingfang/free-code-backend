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

    /**
     * 全量替换模块关联的物料空间（原子）。空列表 = 解除全部关联。
     * <p>
     * 一个空间只属于一个模块（{@code pg_material_space.module_id} 单值）；把别的模块的空间
     * 拉进来等于改绑。默认空间不可关联（1200）。
     */
    ModuleVO setMaterialSpaces(Long moduleId, List<String> spaceIds);

    /**
     * 全量替换模块关联的样式集（原子）。空列表 = 解除全部关联；顺序即优先级。
     * <p>
     * 服务端一次校验模块与样式集存在性并保存，避免前端「读-改-写」的并发覆盖。
     */
    ModuleVO setStyleSets(Long moduleId, List<String> styleSetIds);

    /**
     * 按 URL 段（slug）查模块，不存在时抛 1404。
     * <p>
     * 供公开接口「按模块 + 路径访问页面」使用；渲染器拿到的模块段是 kebab，
     * 与 {@code code}（驼峰）不是同一个东西，不要混用。
     */
    ModuleVO getBySlug(String slug);

    /**
     * 按 URL 段（slug）查模块，不存在时返回 null（聚合读用，避免用异常表达「没有」）。
     */
    ModuleVO getBySlugOrNull(String slug);

    void delete(Long id);
}

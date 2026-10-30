package com.free.page.service;

import com.free.page.model.dto.StyleSetCreateDTO;
import com.free.page.model.dto.StyleSetUpdateDTO;
import com.free.page.model.entity.PgStyleSet;

import java.util.List;

public interface StyleSetService {

    List<PgStyleSet> list();

    /**
     * 按给定 id 顺序批量查询样式集：保持入参顺序与重复项，跳过不存在的 id。
     * 供编辑器 bootstrap 按 module.styleSetIds 的叠加顺序返回。
     */
    List<PgStyleSet> listByIds(List<Long> ids);

    PgStyleSet create(StyleSetCreateDTO dto);

    PgStyleSet getById(Long id);

    PgStyleSet update(StyleSetUpdateDTO dto);

    void delete(Long id);
}

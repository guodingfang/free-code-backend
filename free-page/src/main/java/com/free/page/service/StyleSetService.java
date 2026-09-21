package com.free.page.service;

import com.free.page.model.dto.StyleSetCreateDTO;
import com.free.page.model.dto.StyleSetUpdateDTO;
import com.free.page.model.entity.PgStyleSet;

import java.util.List;

public interface StyleSetService {

    List<PgStyleSet> list();

    PgStyleSet create(StyleSetCreateDTO dto);

    PgStyleSet getById(Long id);

    PgStyleSet update(StyleSetUpdateDTO dto);

    void delete(Long id);
}

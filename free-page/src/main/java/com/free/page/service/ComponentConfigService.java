package com.free.page.service;

import com.free.page.model.entity.PgComponentConfig;

import java.util.List;

public interface ComponentConfigService {

    List<PgComponentConfig> list();

    PgComponentConfig update(Long id, PgComponentConfig config);
}

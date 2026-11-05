package com.free.knowledge.service;

import com.free.common.core.PageResult;
import com.free.knowledge.model.dto.ComponentCapabilityListDTO;
import com.free.knowledge.model.vo.ComponentCapabilityVO;
import com.free.knowledge.model.vo.ComponentSyncResultVO;

public interface ComponentCapabilityService {

    PageResult<ComponentCapabilityVO> list(ComponentCapabilityListDTO dto);

    ComponentCapabilityVO detail(String type);

    ComponentSyncResultVO sync();
}

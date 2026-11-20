package com.free.knowledge.service;

import com.free.common.core.PageResult;
import com.free.knowledge.model.dto.ComponentCapabilityListDTO;
import com.free.knowledge.model.vo.ComponentCapabilityVO;
import com.free.knowledge.model.vo.ComponentSyncResultVO;

import java.util.Map;

public interface ComponentCapabilityService {

    PageResult<ComponentCapabilityVO> list(ComponentCapabilityListDTO dto);

    ComponentCapabilityVO detail(String type);

    ComponentSyncResultVO sync();

    /**
     * 组件知识整体统计：用于「自成长」看板判断知识是否在积累。
     * <p>
     * {@code avgConfidence} 是核心信号：派生契约默认 0.3，随「观测样本」增加而上升。
     * 若这个值长期不动，说明知识自生长没有生效。
     */
    Map<String, Object> stats();
}

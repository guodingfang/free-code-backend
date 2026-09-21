package com.free.system.service;

import com.free.common.core.PageResult;
import com.free.system.model.vo.LogVO;

/**
 * 日志服务
 */
public interface LogService {

    /**
     * 日志分页
     */
    PageResult<LogVO> list(Integer page, Integer pageSize, String keyword, String action);
}

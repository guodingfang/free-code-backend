package com.free.page.service;

import com.free.page.model.vo.PageBootstrapVO;

/**
 * 编辑器启动聚合读接口。
 */
public interface PageBootstrapService {

    /**
     * 聚合一页编辑器首屏所需的数据。
     * page 不存在时抛业务异常；其余子资源失败只降级，不使整个接口失败。
     */
    PageBootstrapVO bootstrap(Long pageId);
}

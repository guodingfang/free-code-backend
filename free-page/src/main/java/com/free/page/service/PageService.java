package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.PageCreateDTO;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.PageVersionVO;

import java.util.List;
import java.util.Map;

/**
 * 页面服务（元数据 + schema 核心）
 */
public interface PageService {

    /** 列表 */
    PageResult<PageMetaVO> list(Integer page, Integer pageSize, String keyword, String status, Boolean deleted);

    /** 新建 */
    PageMetaVO create(PageCreateDTO dto);

    /** 打开页面（返回完整 PageSchema） */
    Map<String, Object> getSchema(Long id);

    /** 保存工作副本 */
    PageMetaVO saveSchema(Long id, Map<String, Object> schema, String operator);

    /** 删除（软删） */
    void delete(Long id);

    /** 发布 */
    PageMetaVO publish(Long id, String operator);

    /** 下线 */
    PageMetaVO offline(Long id);

    /** 恢复 */
    PageMetaVO restore(Long id);

    /** 回滚 */
    Map<String, Object> rollback(Long id, Integer version);

    /** 复制 */
    PageMetaVO copy(Long id, String name, String author);

    /** 存为模板 */
    Map<String, Object> saveAsTemplate(Long id, String name, String description, String author);

    /** 归属模块 */
    PageMetaVO setModule(Long id, Long moduleId);

    /** 版本列表 */
    List<PageVersionVO> versions(Long id);
}

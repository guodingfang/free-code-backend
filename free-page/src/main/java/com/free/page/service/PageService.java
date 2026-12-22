package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.PageCreateDTO;
import com.free.page.model.vo.PageEnvVO;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.PageVersionVO;

import java.util.List;
import java.util.Map;

/**
 * 页面服务（元数据 + schema 核心）
 */
public interface PageService {

    /** 列表 */
    PageResult<PageMetaVO> list(Integer page, Integer pageSize, String keyword, String status,
                                Long moduleId, String path, Boolean deleted);

    /** 新建 */
    PageMetaVO create(PageCreateDTO dto, Long authorId, String author);

    /** 打开页面（返回完整 PageSchema） */
    Map<String, Object> getSchema(Long id);

    /**
     * 读取某环境的页面内容（供公开接口使用）。
     * <p>
     * env 缺省为 prod：
     * <ul>
     *   <li>{@code dev}：始终读取工作副本，未发布 / 已下线也可读，不使用部署指针；</li>
     *   <li>{@code test} / {@code pre} / {@code prod}：按环境部署指针读取不可变快照，
     *       未部署 / 快照缺失统一抛 1100。</li>
     * </ul>
     * 返回结构与 {@link #getSchema(Long)} 同形。
     */
    Map<String, Object> getPublishedSchema(Long id, String env);

    /** 保存工作副本 */
    PageMetaVO saveSchema(Long id, Map<String, Object> schema);

    /** 删除（软删） */
    void delete(Long id);

    /**
     * 发布：生成新版本快照，并部署到目标环境（缺省 prod）。
     * <p>
     * envs 非空时一次原子更新多个环境；version 为空时补丁位 +1，传了则直接使用（同页不可重复）。
     */
    PageMetaVO publish(Long id, String env, List<String> envs, String version, String remark,
                       Long operatorId, String operator);

    /** 下线：指定环境只移除该环境指针；env 为空则移除全部指针并置页面为 offline */
    PageMetaVO offline(Long id, String env);

    /** 把已有版本绑定到指定环境（不产生新版本） */
    PageEnvVO deploy(Long id, String version, String env, Long operatorId, String operator);

    /** 恢复 */
    PageMetaVO restore(Long id);

    /** 回滚 */
    Map<String, Object> rollback(Long id, String version);

    /** 复制 */
    PageMetaVO copy(Long id, String name, Long authorId, String author);

    /** 存为模板 */
    Map<String, Object> saveAsTemplate(Long id, String name, String description, Long authorId, String author);

    /** 归属模块 */
    PageMetaVO setModule(Long id, Long moduleId);

    /**
     * 设置 / 清空访问路径。
     * <p>
     * 校验顺序：路径格式（1001）→ 页面已归属模块（1406）→ 同模块内未重复（1407）。
     * 传空串表示清空路径，页面退回只能用 {@code /<pageId>} 访问。
     */
    PageMetaVO setPath(Long id, String path);

    /**
     * 按「模块 + 规范化路径」反查页面 id（公开接口按路径访问时使用）。
     * <p>
     * 该模块下没有页面时抛 1405；path 由调用方先用
     * {@link com.free.page.util.PagePathSupport#normalize(String)} 规范化。
     */
    Long findPageIdByPath(Long moduleId, String pathNorm);

    /** 版本列表 */
    List<PageVersionVO> versions(Long id);
}

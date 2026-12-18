package com.free.page.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.free.page.model.entity.PgPage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface PgPageMapper extends BaseMapper<PgPage> {

    /**
     * 查询回收站（deleted = 1）。
     * <p>
     * 必须走自定义 SQL：PgPage 上有 @TableLogic，MyBatis-Plus 会给所有内建方法
     * 无条件追加 deleted = 0，用 LambdaQueryWrapper 再拼 deleted = 1 只会得到
     * "deleted = 0 AND deleted = 1" 的恒空结果集。
     */
    @Select("""
            <script>
            SELECT * FROM pg_page WHERE deleted = 1
            <if test="keyword != null and keyword != ''">
                AND name LIKE CONCAT('%', #{keyword}, '%')
            </if>
            <if test="status != null and status != ''">
                AND status = #{status}
            </if>
            <if test="moduleId != null">
                AND module_id = #{moduleId}
            </if>
            <if test="path != null and path != ''">
                AND path_norm LIKE CONCAT('%', #{path}, '%')
            </if>
            ORDER BY updated_at DESC
            </script>
            """)
    IPage<PgPage> selectDeletedPage(IPage<PgPage> page,
                                    @Param("keyword") String keyword,
                                    @Param("status") String status,
                                    @Param("moduleId") Long moduleId,
                                    @Param("path") String path);

    /**
     * 普通页面列表，按页面 ACL 过滤。
     * 无 ACL 的页面保持原行为（所有登录用户可见）；有 ACL 时只返回 owner / user / role 可见页面。
     */
    @Select("""
            <script>
            SELECT p.* FROM pg_page p
            WHERE p.deleted = 0
            <if test="keyword != null and keyword != ''">
                AND p.name LIKE CONCAT('%', #{keyword}, '%')
            </if>
            <if test="status != null and status != ''">
                AND p.status = #{status}
            </if>
            <if test="moduleId != null">
                AND p.module_id = #{moduleId}
            </if>
            <if test="path != null and path != ''">
                AND p.path_norm LIKE CONCAT('%', #{path}, '%')
            </if>
            AND (
                NOT EXISTS (SELECT 1 FROM pg_page_acl a WHERE a.page_id = p.id)
                OR p.author_id = #{userId}
                OR EXISTS (
                    SELECT 1 FROM pg_page_acl a
                    WHERE a.page_id = p.id AND a.subject_type = 'user' AND a.subject_id = #{userId}
                )
                <if test="roleIds != null and roleIds.size() > 0">
                    OR EXISTS (
                        SELECT 1 FROM pg_page_acl a
                        WHERE a.page_id = p.id AND a.subject_type = 'role'
                          AND a.subject_id IN
                          <foreach collection="roleIds" item="roleId" open="(" separator="," close=")">
                              #{roleId}
                          </foreach>
                    )
                </if>
            )
            ORDER BY p.updated_at DESC
            </script>
            """)
    IPage<PgPage> selectVisiblePage(IPage<PgPage> page,
                                    @Param("keyword") String keyword,
                                    @Param("status") String status,
                                    @Param("moduleId") Long moduleId,
                                    @Param("path") String path,
                                    @Param("userId") Long userId,
                                    @Param("roleIds") List<Long> roleIds);

    /**
     * 直接写 path / path_norm，允许写 NULL（清空路径）。
     * <p>
     * 不能用 {@code updateById}：MyBatis-Plus 默认 NOT_NULL 策略会跳过 null 字段，
     * 清空路径就变成静默无效。这里显式 SET，null 就是 null。
     */
    @Update("UPDATE pg_page SET path = #{path}, path_norm = #{pathNorm} WHERE id = #{id} AND deleted = 0")
    int updatePath(@Param("id") Long id,
                   @Param("path") String path,
                   @Param("pathNorm") String pathNorm);

    /**
     * 按 id 查询（含已逻辑删除的行）。
     * selectById 会被 @TableLogic 追加 deleted = 0，永远查不到回收站里的页面。
     */
    @Select("SELECT * FROM pg_page WHERE id = #{id}")
    PgPage selectByIdIncludeDeleted(@Param("id") Long id);

    /**
     * 从回收站恢复。
     * updateById 同样带 deleted = 0 条件，对已删除行影响 0 行且不抛异常，
     * 因此必须用自定义 UPDATE 绕过，并用影响行数判断是否真的恢复了。
     */
    @Update("UPDATE pg_page SET deleted = 0 WHERE id = #{id} AND deleted = 1")
    int restoreById(@Param("id") Long id);
}

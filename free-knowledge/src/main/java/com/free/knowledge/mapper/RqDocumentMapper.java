package com.free.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.free.knowledge.model.entity.RqDocument;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface RqDocumentMapper extends BaseMapper<RqDocument> {

    /**
     * 文档列表，按 ACL + 密级过滤。
     * <p>
     * 无 ACL 的文档保持原行为（public/internal 登录用户可见，confidential 仅 owner/admin）；
     * 一旦配置 ACL，只返回 owner / 被授权 user / 被授权 role 的文档。
     */
    @Select("""
            <script>
            SELECT p.* FROM rq_document p
            WHERE p.deleted = 0
            <if test="keyword != null and keyword != ''">
                AND p.title LIKE CONCAT('%', #{keyword}, '%')
            </if>
            <if test="tag != null and tag != ''">
                AND JSON_CONTAINS(p.tags, JSON_QUOTE(#{tag}))
            </if>
            <if test="docType != null and docType != ''">
                AND p.doc_type = #{docType}
            </if>
            <if test="moduleId != null">
                AND p.module_id = #{moduleId}
            </if>
            <if test="status != null and status != ''">
                AND p.status = #{status}
            </if>
            <if test="sourceType != null and sourceType != ''">
                AND p.source_type = #{sourceType}
            </if>
            <if test="sensitivity != null and sensitivity != ''">
                AND p.sensitivity = #{sensitivity}
            </if>
            <if test="ownerId != null">
                AND p.owner_id = #{ownerId}
            </if>
            AND (
                p.owner_id = #{userId}
                OR EXISTS (
                    SELECT 1 FROM rq_document_acl a
                    WHERE a.document_id = p.id AND a.subject_type = 'user' AND a.subject_id = #{userId}
                )
                <if test="roleIds != null and roleIds.size() > 0">
                    OR EXISTS (
                        SELECT 1 FROM rq_document_acl a
                        WHERE a.document_id = p.id AND a.subject_type = 'role'
                          AND a.subject_id IN
                          <foreach collection="roleIds" item="roleId" open="(" separator="," close=")">
                              #{roleId}
                          </foreach>
                    )
                </if>
                OR (
                    NOT EXISTS (SELECT 1 FROM rq_document_acl a WHERE a.document_id = p.id)
                    AND (p.sensitivity IS NULL OR p.sensitivity &lt;&gt; 'confidential')
                )
            )
            ORDER BY p.updated_at DESC
            </script>
            """)
    IPage<RqDocument> selectVisiblePage(IPage<RqDocument> page,
                                        @Param("keyword") String keyword,
                                        @Param("tag") String tag,
                                        @Param("docType") String docType,
                                        @Param("moduleId") Long moduleId,
                                        @Param("status") String status,
                                        @Param("sourceType") String sourceType,
                                        @Param("sensitivity") String sensitivity,
                                        @Param("ownerId") Long ownerId,
                                        @Param("userId") Long userId,
                                        @Param("roleIds") List<Long> roleIds);
}

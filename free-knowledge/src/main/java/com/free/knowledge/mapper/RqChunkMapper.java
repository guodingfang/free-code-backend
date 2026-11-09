package com.free.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.projection.ChunkSearchHit;
import com.free.knowledge.model.projection.EmbedCandidate;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface RqChunkMapper extends BaseMapper<RqChunk> {

    /**
     * embed 任务候选：只取当前版本的切块，并带出文档主档的过滤字段。
     * <p>
     * force=false 时跳过已 embedded 且模型/维度与当前配置一致的切块。
     */
    List<EmbedCandidate> selectEmbedCandidates(@Param("documentId") Long documentId,
                                               @Param("version") Integer version,
                                               @Param("moduleId") Long moduleId,
                                               @Param("force") boolean force,
                                               @Param("model") String model,
                                               @Param("dimension") int dimension,
                                               @Param("limit") int limit);

    /**
     * 重建索引前物理删除旧切块。
     * <p>
     * {@code @TableLogic} 会把 delete 改写成 UPDATE；切块是派生数据，
     * 没有保留历史的价值，这里显式走物理 DELETE。
     */
    @Delete("DELETE FROM rq_chunk WHERE document_id = #{documentId} AND version = #{version}")
    int deleteByDocumentVersion(@Param("documentId") Long documentId,
                                @Param("version") Integer version);

    /**
     * MySQL ngram FULLTEXT 关键词检索（分页）。
     * <p>
     * SQL 与 countSearch 共用 {@code mapper/RqChunkMapper.xml} 里的条件片段，
     * 只返回排序所需字段；正文与 JSON 列由 Service 按 id 批量回表。
     * metricCodes 由 Service 转成带引号的 JSON 字符串（如 {@code "M001"}），
     * 以匹配 JSON_CONTAINS 的 candidate 参数。
     */
    List<ChunkSearchHit> search(@Param("query") String query,
                                @Param("moduleId") Long moduleId,
                                @Param("pageId") Long pageId,
                                @Param("metricCodes") List<String> metricCodes,
                                @Param("sensitivities") List<String> sensitivities,
                                @Param("statuses") List<String> statuses,
                                @Param("chunkTypes") List<String> chunkTypes,
                                @Param("docType") String docType,
                                @Param("tags") List<String> tags,
                                @Param("ownerId") Long ownerId,
                                @Param("offset") int offset,
                                @Param("limit") int limit);

    /** 与 search 完全相同的筛选条件，返回命中总数 */
    long countSearch(@Param("query") String query,
                     @Param("moduleId") Long moduleId,
                     @Param("pageId") Long pageId,
                     @Param("metricCodes") List<String> metricCodes,
                     @Param("sensitivities") List<String> sensitivities,
                     @Param("statuses") List<String> statuses,
                     @Param("chunkTypes") List<String> chunkTypes,
                     @Param("docType") String docType,
                     @Param("tags") List<String> tags,
                     @Param("ownerId") Long ownerId);
}

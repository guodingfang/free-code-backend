package com.free.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.free.knowledge.model.entity.RqMetricSuggestion;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface RqMetricSuggestionMapper extends BaseMapper<RqMetricSuggestion> {

    /**
     * 已被用户删除的候选名（逻辑删除）。重新抽取时用于抑制，避免删掉的错误候选又冒出来。
     */
    @Select("SELECT normalized_name FROM rq_metric_suggestion "
            + "WHERE document_id = #{documentId} AND deleted = 1")
    List<String> selectDeletedNames(@Param("documentId") Long documentId);
}

package com.free.knowledge.service;

import com.free.common.core.PageResult;
import com.free.knowledge.model.dto.MetricSuggestionActionDTO;
import com.free.knowledge.model.dto.MetricSuggestionBatchCreateDTO;
import com.free.knowledge.model.dto.MetricSuggestionBatchDeleteDTO;
import com.free.knowledge.model.dto.MetricSuggestionCreateDTO;
import com.free.knowledge.model.dto.MetricSuggestionListDTO;
import com.free.knowledge.model.dto.MetricSuggestionRebuildDTO;
import com.free.knowledge.model.vo.MetricSuggestionVO;

public interface MetricSuggestionService {

    PageResult<MetricSuggestionVO> list(MetricSuggestionListDTO dto);

    /** 由候选一键创建指标（默认 status=draft，补完口径后再启用） */
    MetricSuggestionVO create(MetricSuggestionCreateDTO dto, Long userId, String username);

    /** 批量创建：逐条处理，单条失败不影响其它；最多 50 个 */
    BatchCreateResult batchCreate(MetricSuggestionBatchCreateDTO dto, Long userId, String username);

    /** 忽略候选，后续重复导入不再打扰 */
    MetricSuggestionVO ignore(Long id);

    /** 移除候选（逻辑删除）；之后同一文档重新抽取不会再生成它 */
    void delete(Long id);

    /** 批量移除，最多 100 个；单条失败不影响其它 */
    BatchDeleteResult batchDelete(MetricSuggestionBatchDeleteDTO dto);

    /** 重新抽取某篇文档的候选 */
    SuggestionResult rebuild(MetricSuggestionRebuildDTO dto, Long userId, String username);

    /** 导入 / 重建索引后调用：抽取并落库，异常由调用方 fail-open */
    SuggestionResult suggest(Long documentId, Integer version);

    record SuggestionResult(int extracted, int created, int updated, int skipped) {
    }

    record BatchCreateResult(java.util.List<Created> created,
                             java.util.List<Skipped> skipped,
                             java.util.List<Failed> failed) {
    }

    record Created(Long suggestionId, Long metricId, String code, String name) {
    }

    record Skipped(Long suggestionId, Long metricId, String reason) {
    }

    record Failed(Long suggestionId, String message) {
    }

    record BatchDeleteResult(int deleted, java.util.List<Long> skipped,
                             java.util.List<Failed> failed) {
    }
}

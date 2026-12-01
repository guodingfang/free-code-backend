package com.free.ai.repository;

import com.free.ai.model.document.AiQualityItem;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

/**
 * 质量改进项仓储。
 * <p>
 * 方法名刻意贴合查询场景，避免在 Service 里写 {@code MongoTemplate} 拼条件 ——
 * 拼接式查询改了没人知道影响面，具名方法至少能被搜索到。
 */
public interface AiQualityItemRepository extends MongoRepository<AiQualityItem, String> {

    Optional<AiQualityItem> findByDedupKey(String dedupKey);

    List<AiQualityItem> findByStatusOrderByCreatedAtDesc(String status);

    List<AiQualityItem> findByStatusInOrderByCreatedAtDesc(List<String> statuses);

    List<AiQualityItem> findByStatusAndTypeOrderByCreatedAtDesc(String status, String type);

    List<AiQualityItem> findByStatusAndSourceOrderByCreatedAtDesc(String status, String source);

    List<AiQualityItem> findByTypeOrderByCreatedAtDesc(String type);

    List<AiQualityItem> findBySourceOrderByCreatedAtDesc(String source);

    List<AiQualityItem> findAllByOrderByCreatedAtDesc();

    List<AiQualityItem> findTop100ByOrderByCreatedAtDesc();

    long countByStatus(String status);

    long countByStatusAndSource(String status, String source);
}

package com.free.ai.repository;

import com.free.ai.model.document.AiGenSample;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface AiGenSampleRepository extends MongoRepository<AiGenSample, String> {

    Optional<AiGenSample> findByDedupKey(String dedupKey);

    List<AiGenSample> findByPageIdOrderByUpdatedAtDesc(String pageId);

    List<AiGenSample> findByStatusOrderByUpdatedAtDesc(String status);

    List<AiGenSample> findBySourceAndStatusOrderByUpdatedAtDesc(String source, String status);

    /** 采集/候选生成的扫描入口：按时间窗口取，倒序（最新优先） */
    List<AiGenSample> findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(LocalDateTime since);

    List<AiGenSample> findTop1000BySourceAndCreatedAtAfterOrderByCreatedAtDesc(
            String source, LocalDateTime since);

    long countBySource(String source);

    long countByStatus(String status);

    /** 同一需求是否已有样本（候选去重用） */
    List<AiGenSample> findByPromptHash(String promptHash);
}

package com.free.ai.repository;

import com.free.ai.model.document.AiQualityCandidate;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiQualityCandidateRepository extends MongoRepository<AiQualityCandidate, String> {

    Optional<AiQualityCandidate> findByPromptHash(String promptHash);

    /**
     * 按页面查候选（最新在前）。
     * <p>
     * <b>这是「一个页面最多一道题」的判重入口</b>。
     * 不能按 promptHash 判重 —— 那只看题面文字，改一下措辞就是另一条候选。
     */
    List<AiQualityCandidate> findByPageIdOrderByCreatedAtDesc(String pageId);

    /** 该页面有没有已进题库的候选（用于拒绝重复登记） */
    List<AiQualityCandidate> findByPageIdAndStatus(String pageId, String status);

    List<AiQualityCandidate> findByStatusOrderByMagnitudeDesc(String status);

    List<AiQualityCandidate> findAllByOrderByCreatedAtDesc();

    List<AiQualityCandidate> findBySampleId(String sampleId);

    long countByStatus(String status);
}

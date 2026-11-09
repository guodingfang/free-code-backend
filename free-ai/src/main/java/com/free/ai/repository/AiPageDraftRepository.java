package com.free.ai.repository;

import com.free.ai.model.document.AiPageDraftDoc;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.Update;

import java.time.LocalDateTime;
import java.util.Optional;

public interface AiPageDraftRepository extends MongoRepository<AiPageDraftDoc, String> {

    Optional<AiPageDraftDoc> findByIdAndUserId(String id, String userId);

    /**
     * 条件更新状态：只有当前状态等于 expected 时才生效，用于确认/驳回/替代的并发保护。
     *
     * @return 修改行数，0 表示状态已被其他请求改变
     */
    @Query("{ '_id': ?0, 'userId': ?1, 'status': ?2 }")
    @Update("{ '$set': { 'status': ?3, 'updatedAt': ?4 } }")
    long updateStatus(String id, String userId, String expectedStatus,
                      String newStatus, LocalDateTime updatedAt);

    /**
     * 确认时同时写入用户编辑后的 Plan，语义同 {@link #updateStatus}。
     */
    @Query("{ '_id': ?0, 'userId': ?1, 'status': ?2 }")
    @Update("{ '$set': { 'status': ?3, 'planJson': ?4, 'updatedAt': ?5 } }")
    long updateStatusAndPlan(String id, String userId, String expectedStatus,
                             String newStatus, String planJson, LocalDateTime updatedAt);
}

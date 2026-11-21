package com.free.ai.repository;

import com.free.ai.model.document.AiGenVariant;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface AiGenVariantRepository extends MongoRepository<AiGenVariant, String> {

    List<AiGenVariant> findByStatusOrderByCreatedAtDesc(String status);

    List<AiGenVariant> findByStatusInOrderByCreatedAtDesc(List<String> statuses);

    List<AiGenVariant> findAllByOrderByCreatedAtDesc();
}

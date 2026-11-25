package com.free.ai.repository;

import com.free.ai.model.document.AiEvalPolicy;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiEvalPolicyRepository extends MongoRepository<AiEvalPolicy, String> {

    Optional<AiEvalPolicy> findByVersion(String version);

    Optional<AiEvalPolicy> findFirstByActiveTrueOrderByUpdatedAtDesc();

    List<AiEvalPolicy> findAllByOrderByCreatedAtDesc();

    List<AiEvalPolicy> findByActiveTrue();
}

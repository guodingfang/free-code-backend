package com.free.eval.repository;

import com.free.eval.model.document.AiEvalCapabilityRule;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiEvalCapabilityRuleRepository extends MongoRepository<AiEvalCapabilityRule, String> {

    Optional<AiEvalCapabilityRule> findByVersion(String version);

    Optional<AiEvalCapabilityRule> findFirstByActiveTrueOrderByUpdatedAtDesc();

    List<AiEvalCapabilityRule> findByActiveTrue();

    List<AiEvalCapabilityRule> findAllByOrderByCreatedAtDesc();
}

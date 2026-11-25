package com.free.eval.repository;

import com.free.eval.model.document.AiEvalCaseSet;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiEvalCaseSetRepository extends MongoRepository<AiEvalCaseSet, String> {

    Optional<AiEvalCaseSet> findByVersion(String version);

    Optional<AiEvalCaseSet> findFirstByActiveTrueOrderByUpdatedAtDesc();

    List<AiEvalCaseSet> findAllByOrderByCreatedAtDesc();

    List<AiEvalCaseSet> findByActiveTrue();
}

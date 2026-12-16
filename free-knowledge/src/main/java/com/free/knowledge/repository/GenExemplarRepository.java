package com.free.knowledge.repository;

import com.free.knowledge.model.document.GenExemplarDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface GenExemplarRepository extends MongoRepository<GenExemplarDoc, String> {

    GenExemplarDoc findBySchemaHash(String schemaHash);

    List<GenExemplarDoc> findByPromptSignature(String promptSignature);

    List<GenExemplarDoc> findByEnabledTrueOrderByQualityDesc();

    long countByEnabledTrue();
}

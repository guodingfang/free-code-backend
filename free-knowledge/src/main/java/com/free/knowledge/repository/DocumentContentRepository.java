package com.free.knowledge.repository;

import com.free.knowledge.model.document.DocumentContentDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface DocumentContentRepository extends MongoRepository<DocumentContentDoc, String> {

    Optional<DocumentContentDoc> findByDocumentIdAndVersion(Long documentId, Integer version);

    void deleteByDocumentIdAndVersion(Long documentId, Integer version);
}

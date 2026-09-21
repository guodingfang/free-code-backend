package com.free.page.repository;

import com.free.page.model.document.ComponentContentDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ComponentContentRepository extends MongoRepository<ComponentContentDoc, String> {

    ComponentContentDoc findByComponentId(String componentId);

    void deleteByComponentId(String componentId);
}

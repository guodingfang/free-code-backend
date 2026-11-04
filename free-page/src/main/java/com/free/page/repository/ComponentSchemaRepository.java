package com.free.page.repository;

import com.free.page.model.document.ComponentSchemaDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ComponentSchemaRepository extends MongoRepository<ComponentSchemaDoc, String> {

    ComponentSchemaDoc findByComponentId(String componentId);

    void deleteByComponentId(String componentId);
}

package com.free.page.repository;

import com.free.page.model.document.TemplateSchemaDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface TemplateSchemaRepository extends MongoRepository<TemplateSchemaDoc, String> {

    TemplateSchemaDoc findByTemplateId(String templateId);

    void deleteByTemplateId(String templateId);
}

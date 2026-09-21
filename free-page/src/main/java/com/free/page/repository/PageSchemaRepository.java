package com.free.page.repository;

import com.free.page.model.document.PageSchemaDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface PageSchemaRepository extends MongoRepository<PageSchemaDoc, String> {

    PageSchemaDoc findByPageId(String pageId);

    void deleteByPageId(String pageId);
}

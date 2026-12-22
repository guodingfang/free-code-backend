package com.free.page.repository;

import com.free.page.model.document.PageSchemaVersionDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface PageSchemaVersionRepository extends MongoRepository<PageSchemaVersionDoc, String> {

    PageSchemaVersionDoc findByPageIdAndVersion(String pageId, String version);
}

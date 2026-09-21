package com.free.page.repository;

import com.free.page.model.document.PageSchemaVersionDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface PageSchemaVersionRepository extends MongoRepository<PageSchemaVersionDoc, String> {

    List<PageSchemaVersionDoc> findByPageIdOrderByVersionDesc(String pageId);
}

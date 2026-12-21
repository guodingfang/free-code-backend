package com.free.page.repository;

import com.free.page.model.document.PageSchemaDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Collection;
import java.util.List;

public interface PageSchemaRepository extends MongoRepository<PageSchemaDoc, String> {

    PageSchemaDoc findByPageId(String pageId);

    /** 批量取工作副本（菜单接口一次取完，避免逐页查 Mongo）。 */
    List<PageSchemaDoc> findByPageIdIn(Collection<String> pageIds);

    void deleteByPageId(String pageId);
}

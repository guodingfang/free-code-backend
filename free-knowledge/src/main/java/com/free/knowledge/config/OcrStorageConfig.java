package com.free.knowledge.config;

import com.free.knowledge.config.KnowledgeProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.convert.MongoConverter;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;

/**
 * OCR 原件存储的 GridFS 配置。
 * <p>
 * 单独一个 bucket（默认 {@code rq_doc_originals}），不混进业务集合，便于按 bucket 做生命周期管理
 * （删除文档时整批清、按天清理孤儿原件）。
 */
@Configuration
public class OcrStorageConfig {

    @Bean
    public GridFsTemplate ocrGridFsTemplate(MongoDatabaseFactory factory,
                                            MongoConverter converter,
                                            KnowledgeProperties properties) {
        return new GridFsTemplate(factory, converter,
                properties.getOcr().getOriginalBucket());
    }
}

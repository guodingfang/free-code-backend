package com.free.page.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.convert.MongoConverter;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;

/**
 * 物料文件存储配置：独立的 GridFS bucket。
 * <p>
 * 不要与 free-ai 的 {@code ai_images} 混用：物料永久保留且会被 PageSchema 的 URL 引用，
 * AI 参考图 7 天过期且只在请求参数里出现，二者清理策略完全不同。
 */
@Configuration
public class MaterialStorageConfig {

    @Bean
    public GridFsTemplate materialGridFsTemplate(MongoDatabaseFactory factory,
                                                 MongoConverter converter,
                                                 MaterialProperties properties) {
        return new GridFsTemplate(factory, converter, properties.getBucket());
    }
}

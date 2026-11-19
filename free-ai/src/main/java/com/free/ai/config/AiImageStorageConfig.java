package com.free.ai.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.convert.MongoConverter;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;

/**
 * AI 参考图的 GridFS 配置。
 * <p>
 * 独立 bucket（默认 {@code ai_images}），与未来物料系统的 bucket 分开：
 * 参考图 7 天过期，物料永久，两者的清理策略完全不同，混在一个 bucket 里会互相误删。
 */
@Configuration
public class AiImageStorageConfig {

    @Bean
    public GridFsTemplate aiImageGridFsTemplate(MongoDatabaseFactory factory,
                                                MongoConverter converter,
                                                AiProperties properties) {
        return new GridFsTemplate(factory, converter, properties.getImages().getBucket());
    }
}

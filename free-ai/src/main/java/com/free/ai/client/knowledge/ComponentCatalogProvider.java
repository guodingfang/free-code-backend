package com.free.ai.client.knowledge;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 页面场景可用的组件目录来源。
 * <p>
 * 前端可以在 {@code context.componentCatalog} 里直接上传目录；未上传时由实现方从
 * free-knowledge 的组件能力表补齐。返回 {@code null} 表示目录不可用，调用方应保持原上下文，
 * 不能因此阻塞生成。
 */
public interface ComponentCatalogProvider {

    /** 紧凑目录数组：[{type,name,group,source,desc,useWhen,childTypes}]；不可用时返回 null */
    JsonNode fetchCatalog();
}

package com.free.knowledge.service.support;

import java.util.Set;

/**
 * 知识域枚举值。P0 用字符串存库，集中在这里做白名单校验，避免各处散落。
 */
public final class KnowledgeConstants {

    private KnowledgeConstants() {
    }

    public static final Set<String> DOC_TYPES = Set.of("requirement", "design", "metric", "other");
    public static final Set<String> SENSITIVITIES = Set.of("public", "internal", "confidential");
    public static final Set<String> DOC_STATUSES = Set.of("draft", "active", "archived");

    public static final String DOC_TYPE_REQUIREMENT = "requirement";
    public static final String SENSITIVITY_INTERNAL = "internal";
    public static final String STATUS_ACTIVE = "active";

    public static final String SOURCE_MANUAL = "manual";

    public static final String INGEST_PENDING = "pending";
    public static final String INGEST_CHUNKED = "chunked";
    public static final String INGEST_FAILED = "failed";

    public static final String EMBEDDING_NONE = "none";
    /** P0 未接向量，对外把 none 映射为 skipped，与前端枚举对齐 */
    public static final String EMBEDDING_SKIPPED = "skipped";

    public static final String CHUNK_REQUIREMENT = "requirement";
    public static final String CHUNK_METRIC_DEF = "metric_def";
    public static final String CHUNK_ACCEPTANCE = "acceptance";
    public static final String CHUNK_TABLE = "table";
    public static final String CHUNK_NARRATIVE = "narrative";
    public static final Set<String> CHUNK_TYPES = Set.of(CHUNK_REQUIREMENT, CHUNK_METRIC_DEF,
            CHUNK_ACCEPTANCE, CHUNK_TABLE, CHUNK_NARRATIVE);

    public static final String SENSITIVITY_CONFIDENTIAL = "confidential";

    public static final String JOB_INGEST = "ingest";
    public static final String JOB_REINDEX = "reindex";
    public static final String JOB_PAGE_INDEX = "page_index";
    public static final String STAGE_INDEXED = "indexed";

    public static final String JOB_RUNNING = "running";
    public static final String JOB_SUCCEEDED = "succeeded";
    public static final String JOB_FAILED = "failed";

    // ---- 指标 ----
    public static final Set<String> METRIC_CALC_MODES =
            Set.of("remote", "local", "metric_service");
    public static final Set<String> METRIC_GRANULARITIES = Set.of("day", "month", "year");
    public static final Set<String> METRIC_STATUSES = Set.of("draft", "active", "archived");
    public static final String CALC_MODE_REMOTE = "remote";
    public static final String METRIC_ACTIVE = "active";

    // ---- 指标 ↔ 数据源绑定 ----
    public static final Set<String> ENVS = Set.of("test", "pre", "prod");
    public static final String ENV_PROD = "prod";
    public static final String LINK_ACTION_BIND = "bind";
    public static final String LINK_ACTION_UNBIND = "unbind";
    public static final String LINK_ACTION_LIST = "list";
    public static final Set<String> LINK_ACTIONS =
            Set.of(LINK_ACTION_BIND, LINK_ACTION_UNBIND, LINK_ACTION_LIST);

    // ---- 统一关联节点类型 ----
    public static final String NODE_DOCUMENT = "document";
    public static final String NODE_PAGE = "page";
    public static final String NODE_METRIC = "metric";
    public static final String NODE_DATA_SOURCE = "dataSource";
    public static final Set<String> LINK_NODE_TYPES =
            Set.of(NODE_DOCUMENT, NODE_PAGE, NODE_METRIC, NODE_DATA_SOURCE);

    // ---- 文档 ↔ 页面 / 指标关联 ----
    public static final Set<String> PAGE_RELATION_TYPES =
            Set.of("implements", "mentions", "affects");
    public static final Set<String> METRIC_RELATION_TYPES =
            Set.of("defines", "uses", "acceptance");
    public static final Set<String> LINK_SOURCES = Set.of("manual", "auto");
    public static final String PAGE_RELATION_IMPLEMENTS = "implements";
    public static final String METRIC_RELATION_DEFINES = "defines";
    public static final String LINK_SOURCE_MANUAL = "manual";
}

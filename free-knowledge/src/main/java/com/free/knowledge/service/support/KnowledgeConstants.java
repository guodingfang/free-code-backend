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
    public static final String STATUS_DRAFT = "draft";
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_ARCHIVED = "archived";

    public static final String SOURCE_MANUAL = "manual";
    public static final String SOURCE_API = "api";
    public static final String SOURCE_UPLOAD = "upload";
    public static final String SOURCE_CONFLUENCE = "confluence";
    public static final String SOURCE_YUQUE = "yuque";
    public static final Set<String> SOURCE_TYPES =
            Set.of(SOURCE_MANUAL, SOURCE_API, SOURCE_UPLOAD, SOURCE_CONFLUENCE, SOURCE_YUQUE);

    public static final String INGEST_PENDING = "pending";
    public static final String INGEST_CHUNKED = "chunked";
    public static final String INGEST_FAILED = "failed";

    public static final String EMBEDDING_NONE = "none";
    /** P0 未接向量，对外把 none 映射为 skipped，与前端枚举对齐 */
    public static final String EMBEDDING_SKIPPED = "skipped";
    /** P1：已进入向量化流程，等待/正在调用 embedding */
    public static final String EMBEDDING_PENDING = "pending";
    /** P1：向量已写入 Qdrant */
    public static final String EMBEDDING_EMBEDDED = "embedded";
    /** P1：向量化失败，可由 embed 任务重试 */
    public static final String EMBEDDING_FAILED = "failed";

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
    public static final String JOB_EMBED = "embed";
    public static final String JOB_PAGE_INDEX = "page_index";
    public static final String JOB_CONFLUENCE_SYNC = "confluence_sync";
    public static final String JOB_YUQUE_SYNC = "yuque_sync";
    public static final String STAGE_INDEXED = "indexed";
    public static final String STAGE_EMBEDDED = "embedded";
    /** Confluence 空间同步部分成功（有单页失败） */
    public static final String STAGE_SYNCED_PARTIAL = "synced_partial";
    public static final String STAGE_SYNCED = "synced";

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
    /** 确认自动发现的关联（指标） */
    public static final String LINK_ACTION_CONFIRM = "confirm";
    /** 忽略自动发现的关联（指标） */
    public static final String LINK_ACTION_REJECT = "reject";
    public static final Set<String> LINK_ACTIONS =
            Set.of(LINK_ACTION_BIND, LINK_ACTION_UNBIND, LINK_ACTION_LIST,
                    LINK_ACTION_CONFIRM, LINK_ACTION_REJECT);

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
    public static final String LINK_SOURCE_AUTO = "auto";

    /** 指标关联状态：自动发现 → 待确认；人工绑定 / 确认 → 已确认；用户忽略 → rejected */
    public static final String LINK_STATUS_SUGGESTED = "suggested";
    public static final String LINK_STATUS_CONFIRMED = "confirmed";
    public static final String LINK_STATUS_REJECTED = "rejected";
    public static final Set<String> METRIC_LINK_STATUSES =
            Set.of(LINK_STATUS_SUGGESTED, LINK_STATUS_CONFIRMED, LINK_STATUS_REJECTED);

    /** 待建指标候选状态 */
    public static final String METRIC_SUGGESTION_PENDING = "pending";
    public static final String METRIC_SUGGESTION_CREATED = "created";
    public static final String METRIC_SUGGESTION_IGNORED = "ignored";
    public static final Set<String> METRIC_SUGGESTION_STATUSES =
            Set.of(METRIC_SUGGESTION_PENDING, METRIC_SUGGESTION_CREATED, METRIC_SUGGESTION_IGNORED);
}

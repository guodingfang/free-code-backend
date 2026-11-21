package com.free.knowledge.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 生成范例池：从「校验零错误」的历史生成结果里沉淀出来的 few-shot 语料。
 * <p>
 * 与 {@code rq_page_logic}（已发布页面骨架）的分工：
 * <ul>
 *   <li>已发布页面只有个位数，覆盖不了「用一句需求描述要什么页面」这类检索；</li>
 *   <li>范例池的 key 是**需求原文**，正好对上「按需求找相似页面」的检索场景。</li>
 * </ul>
 * 只收零校验错误的结果 —— 有 error 的产物不可信，拿它当范例会教坏模型。
 * <p>
 * 放 Mongo 而不是 MySQL：这是可随时重建的旁路语料，不值得为它加表与迁移脚本。
 */
@Data
@Document(collection = "rq_gen_exemplar")
public class GenExemplarDoc {

    @Id
    private String id;

    /** 需求原文（用户当时的 goal）。检索就按它做相似度。 */
    @Indexed
    private String prompt;

    /** 生成时的模块；同模块范例优先 */
    private Long moduleId;

    /** 来源：产生它的 agent run id，便于回溯 */
    private String sourceRunId;

    /** 场景码（page_draft / page_modify） */
    private String scene;

    /** 抽取出的页面摘要，与 rq_page_index.summary 同口径 */
    private String summary;

    private List<String> elementTypes;
    private List<String> apiCodes;
    private List<String> dictTypes;
    private List<String> variableCodes;
    private List<String> dataSourceCodes;
    private Integer componentCount;

    /** 完整 PageSchema（当范例时要原样喂给模型，所以必须留全量） */
    private Object schema;

    /** schema 指纹，用于去重：同一份 schema 只留一条 */
    @Indexed
    private String schemaHash;

    /** 质量分：零错误基础 1.0，警告多的略降 */
    private Double quality;

    /** 被检索命中次数，用于观察哪些范例真在用 */
    private Integer hitCount = 0;

    /** 可单独下架：自动挖掘难免混入不合适的样本 */
    private Boolean enabled = true;

    private LocalDateTime createdAt;

    private LocalDateTime lastHitAt;
}

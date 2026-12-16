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
 *
 * <h3>它是 few-shot 语料，不是考题来源</h3>
 * ⚠️ 2026-12-02 明确：**考题从 {@code ai_gen_samples}（AI 初稿 → 人最终版）派生，
 * 不从范例池派生。** 两个池的筛选逻辑天生相反：
 * <ul>
 *   <li>few-shot 要**多**：样本越多模型越能学到"这类页面长什么样"，哪怕人后来改过；</li>
 *   <li>考题要**少而准**：一条错题会训练出错误的判定，而判定错了整个评测都不可信。</li>
 * </ul>
 * 混在一起必然要折中，两头都不讨好。所以本类的 {@link #source} 只用于
 * "这个样本该不该进 few-shot 检索"，不参与出题。
 */
@Data
@Document(collection = "rq_gen_exemplar")
public class GenExemplarDoc {

    /** 真实用户生成 */
    public static final String SOURCE_USER = "user";
    /** 评测跑出来的（固定题库，反复跑会产生大量重复样本） */
    public static final String SOURCE_EVAL = "eval";
    /** 迁移时无法判定来源的历史数据 */
    public static final String SOURCE_UNKNOWN = "unknown";

    @Id
    private String id;

    /**
     * 来源：user / eval / unknown。
     * <p>
     * <b>为什么必须区分</b>：实测 172 条里 101 条是"生成类且 prompt 非空"，
     * 但按 prompt 去重后只有 11 个不同需求 —— 就是现有题库那 11 条题被反复跑了多轮。
     * 不区分来源时，这个池子看起来"很丰富"，实际全是复制品。
     * <p>
     * 回溯填的是 {@code unknown}：迁移时无法可靠判定，
     * 编一个 {@code user} 会让统计虚高。
     */
    @Indexed
    private String source;

    /** 需求原文（用户当时的 goal）。检索就按它做相似度。 */
    @Indexed
    private String prompt;

    /**
     * 需求指纹：清洗掉注入段、去空白后的前 60 字。
     * <p>
     * 入库限量与检索去重都用它：同一需求可能有多份 schema 变体，
     * 不按需求收敛，池子会被同一条题反复占满（实测 186 条只对应 35 个需求）。
     */
    @Indexed
    private String promptSignature;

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

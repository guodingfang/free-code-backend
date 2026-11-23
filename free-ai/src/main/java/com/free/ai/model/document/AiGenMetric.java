package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 单次生成的轻量指标记录（自成长闭环的观测底座）。
 * <p>
 * 为什么需要它：{@code ai_eval_runs} 只在「跑评测」时产生，一年也就几十条；
 * 而「生成质量有没有在变好」需要**每次生成**都留一个观测点。
 * free-ai 是所有生成的必经之路，在这里记一条最省事，不需要跨服务采集。
 * <p>
 * 刻意保持轻量（不存 schema、不存 prompt 原文）：只记判定指标与指纹，
 * 单条约几百字节，不会把 Mongo 撑大。要看成品的去看 {@code ai_messages}。
 */
@Data
@Document(collection = "ai_gen_metrics")
public class AiGenMetric {

    @Id
    private String id;

    /** AI 场景码，如 page_generate_from_plan / page_generate / page_modify */
    @Indexed
    private String scene;

    private Long userId;

    /** 校验错误数；结构化场景恒为 0 */
    private int errorCount;

    /** 校验警告数 */
    private int warningCount;

    /** 错误码列表（去重后，只留 code） */
    private List<String> errorCodes;

    /** 警告码列表（去重后，只留 code） */
    private List<String> warningCodes;

    /**
     * 问题定位明细，形如 {@code "PROP_TYPE /elementsMap/x/config/props/configField"}。
     * <p>
     * 为什么必须存：只存 code 时，统计能告诉你「有 PROP_TYPE」，但**说不出是哪个组件哪个属性**，
     * 于是改提示词、修契约都只能靠猜。存了路径，一条聚合就能回答「最近哪个属性错得最多」。
     * 只收有路径的项并去重截断（{@code MAX_ISSUE_PATHS}），避免把单条记录撑大。
     */
    private List<String> issuePaths;

    /** 自动修复的轮数 */
    private int repairRounds;

    /** 解析修复是否发生过（JSON 不合法被再次要求修复） */
    private boolean parseRepaired;

    private boolean truncated;

    private long latencyMs;

    private long totalTokens;

    /**
     * 环境指纹：把「指标变化」归因到具体变量的唯一依据。
     * <p>
     * 没有它，换模型 / 改 prompt / 加注入全都落在同一条曲线上，趋势等于噪声。
     */
    private String fingerprint;

    private String model;

    private String promptVersion;

    @Indexed
    private LocalDateTime createdAt;
}

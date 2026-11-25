package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 改进建议（闭环的中间产物）。
 * <p>
 * 它解决的是「看板只告诉你哪里坏了，不告诉你该干什么」这件事：
 * 归因给出桶之后，必须有人把它翻译成候选动作，才有下一步。
 * <p>
 * <b>效果回写是这张表的立身之本</b>。绝大多数"自成长"都断在"采纳了就结束"——
 * 下次看到同样的失败，你没法判断上次那个改动到底有没有用。
 * 所以每条建议必须写清 {@code targetDimension}（预期改善哪个维度），
 * 采纳后 7 天由定时任务回填 {@code effectValue} 与 {@code verdict}。
 * 没有这四列，前面所有环节都是白做。
 */
@Data
@Document(collection = "ai_quality_suggestions")
public class AiQualitySuggestion {

    /** 建议类型，决定采纳动作走向 */
    public static final String TYPE_CONTRACT_FIX = "CONTRACT_FIX";
    public static final String TYPE_VARIANT_PROPOSAL = "VARIANT_PROPOSAL";
    public static final String TYPE_CASE_ADD = "CASE_ADD";
    public static final String TYPE_RESOURCE_SYNC = "RESOURCE_SYNC";
    public static final String TYPE_CONFIG_FIX = "CONFIG_FIX";
    public static final String TYPE_PROMPT_FIX = "PROMPT_FIX";

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_ACCEPTED = "accepted";
    public static final String STATUS_IGNORED = "ignored";
    public static final String STATUS_EXPIRED = "expired";

    public static final String VERDICT_PENDING = "pending";
    public static final String VERDICT_EFFECTIVE = "effective";
    public static final String VERDICT_NO_EFFECT = "no_effect";
    public static final String VERDICT_WORSE = "worse";
    public static final String VERDICT_UNKNOWN = "unknown";

    @Id
    private String id;

    /** 类型：见 TYPE_* 常量 */
    @Indexed
    private String type;

    /**
     * 去重键：同类型 + 同目标只应有一条待处理建议。
     * <p>
     * 不加这个键，每跑一次评测就会重复生成一批同样的建议，队列立刻变成噪音。
     */
    @Indexed
    private String dedupKey;

    private String title;

    /** 证据摘要（哪个维度、哪几条用例、几次），给人判断用 */
    private String evidence;

    /** 建议动作的可读描述（"加一条变体：图表系列用 bar+line"） */
    private String action;

    /** 动作参数（JSON），执行方据此落地；不在这里存可执行代码 */
    private String actionPayload;

    /** 预期改善的维度（如 requirementCoverage / structureRate） */
    private String targetDimension;

    /** 提议当时的维度值 */
    private Double baselineValue;

    /** 7 天后该维度的实测值；未回写为 null */
    private Double effectValue;

    /** 效果裁决：见 VERDICT_* 常量 */
    @Indexed
    private String verdict;

    /** pending / accepted / ignored / expired */
    @Indexed
    private String status;

    private String decidedBy;

    private LocalDateTime decidedAt;

    /** 效果回写到期时间（采纳后 7 天） */
    private LocalDateTime effectDueAt;

    private LocalDateTime effectCheckedAt;

    private LocalDateTime createdAt;
}

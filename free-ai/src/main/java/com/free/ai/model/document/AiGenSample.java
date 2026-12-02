package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 一条**协作样本**：AI 出了一版稿，人改完之后保存成了另一版。
 * <p>
 * 这是整个「评测 + 自成长」闭环的原料。它存在的唯一理由：
 * 只有把「AI 初稿」和「人最终保存版」**成对**存下来，才能算出 diff，
 * 而 diff 是「不该有什么」（{@code forbiddenTypes}）的唯一来源 ——
 * 单个成功样本只能说明「有什么」。
 *
 * <h3>为什么存 facts 而不是整份 schema</h3>
 * {@code aiFactsJson} / {@code finalFactsJson} 各约 300 字节；两份完整 schema 约 15KB。
 * 这张表要被批量扫描（{@code findTop2000} 级别的聚合），存大字段会成为瓶颈。
 * 需要看原文时，按 {@code pageId} / {@code messageId} 回查即可。
 *
 * <h3>一条样本喂两边</h3>
 * <ul>
 *   <li><b>评测</b>：抽 {@code (prompt, 派生断言)} 变成候选题；</li>
 *   <li><b>自成长</b>：diff 跨样本聚类，变成"人总删 X / 人总加 Y"的规则。</li>
 * </ul>
 *
 * <h3>它和「质量」的关系</h3>
 * 质量页的「人工改动幅度」= {@code diff.magnitude} 的中位数。
 * 那个数与评测通过率**回答不同问题**，不可互相替代。
 */
@Data
@Document("ai_gen_samples")
public class AiGenSample {

    // ---------------------------------------------------------------- source

    /** 真实用户生成 */
    public static final String SOURCE_USER = "user";
    /** 评测跑出来的（固定题库，不能当考题来源） */
    public static final String SOURCE_EVAL = "eval";
    /** 人手工登记（手搭页面，没有初稿） */
    public static final String SOURCE_MANUAL = "manual";

    // ---------------------------------------------------------------- status

    /** 刚采集，还没进候选 */
    public static final String STATUS_OBSERVED = "observed";
    /** 已生成候选题 */
    public static final String STATUS_CANDIDATE = "candidate";
    /** 候选题被人接受，已进题库 */
    public static final String STATUS_ACCEPTED = "accepted";
    /** 候选题被人拒绝 */
    public static final String STATUS_REJECTED = "rejected";

    // ---------------------------------------------------------------- adoption

    public static final String ADOPTION_AS_IS = "asIs";
    public static final String ADOPTION_EDITED = "edited";
    public static final String ADOPTION_DISCARDED = "discarded";

    @Id
    private String id;

    /**
     * 去重键：{@code messageId|pageId}。
     * <p>
     * <b>为什么是这两者的组合</b>：同一次生成（messageId）可能被人保存到多个页面
     * （先存草稿、再另存一份），那是两次不同的协作，各算一条样本；
     * 但同一次生成保存到同一个页面多次，是同一个协作的反复修改 —— 只保留最新。
     */
    @Indexed(unique = true)
    private String dedupKey;

    // ---------------------------------------------------------------- 绑定

    /** AI 助手消息 id（初稿来源） */
    private String messageId;

    /** 生成时的 traceId / runId（Agent 场景才有） */
    private String traceId;

    private String conversationId;

    /** 人最终保存到的页面 id */
    @Indexed
    private String pageId;

    // ---------------------------------------------------------------- 需求

    /**
     * 用户原话（**不含注入**）。
     * <p>
     * 必须用原话：注入的规则/变体只属于"这一次发给模型的消息"，不是用户说过的话。
     * 拿它当候选题的 prompt 时，如果混进了「[额外要求] 页面只保留一个图表网格」，
     * 那道题问的就变成了两次生成之后的东西。
     */
    private String prompt;

    /** 需求原文的指纹，用于候选去重（同一需求反复做只出一条候选题） */
    @Indexed
    private String promptHash;

    private Long moduleId;

    private String scene;

    // ---------------------------------------------------------------- 前后事实

    /** AI 初稿的结构事实（{@code SchemaFacts.toMap()} 序列化）；手搭页面为 null */
    private String aiFactsJson;

    /** 人最终保存版的结构事实 */
    private String finalFactsJson;

    /** 两者的差分（{@code SchemaDiff.toMap()}）；没有初稿时为 null */
    private String diffJson;

    // ---------------------------------------------------------------- 信号

    /** asIs / edited / discarded —— 人有没有改、改没改 */
    @Indexed
    private String adoption;

    /**
     * 页面被发布过。
     * <p>
     * 比 adoption 更强的信号：adoption 只说明"我保存了"，发布说明"我认可它上线"。
     */
    private boolean published;

    private int errorCount;

    private int warningCount;

    /** user / eval / manual */
    @Indexed
    private String source;

    // ---------------------------------------------------------------- 生命周期

    /** observed / candidate / accepted / rejected */
    @Indexed
    private String status;

    /** 关联的候选题 id（生成候选后回填） */
    private String candidateId;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    /** 改动规模：从 diff 里取出来单列一份，好按它做聚合与排序 */
    private int magnitude;

    /** 人话摘要，例如「人删掉了 Button；人补上了 Pagination」 */
    private String diffSummary;

    // ---------------------------------------------------------------- 配对可信度
    //
    // ⚠️ 这一段是为了防"配错了对"。
    // 采集靠 (messageId, pageId) 把「AI 初稿」和「最终版」配起来，
    // 但前端上报的 pageId 可能压根不是这次生成的产物（用户另存、或报错了 id）。
    // 一旦配错，diff 就是两个无关页面的差 —— 会派生出一堆垃圾规则和垃圾题，
    // 而它们在界面上看起来完全正常。所以宁可不产出，也不要产错。

    /** AI 初稿 schema 里自带的 pageId（新页面时是 AI 自己起的名字，page_modify 时是目标页 id） */
    private String aiSchemaPageId;

    /** AI 初稿的元素数 */
    private int aiElementCount;

    /** 最终版的元素数 */
    private int finalElementCount;

    /**
     * 这次配对是否可信。
     * <p>
     * {@code false} 的样本**不参与候选生成、也不计入改动幅度** ——
     * 因为它的 diff 不代表"人改了什么"。
     */
    private boolean pairingOk = true;

    /** pairingOk=false 的原因，给人看 */
    private String pairingNote;
}

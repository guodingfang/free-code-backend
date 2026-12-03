package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 候选题：从一条协作样本派生出的一道题，等人确认后进题库。
 * <p>
 * <b>为什么必须经人确认</b>：派生是确定性的（见 {@code ExpectDeriver}），
 * 但"这条该不该收"是判断题 —— 派生出的断言必然包含那个人的个人偏好
 * （他要 5 列表格，别人可能只要 3 列）。机器不该替团队决定考什么。
 *
 * <h3>为什么放 free-ai 而不放 free-eval</h3>
 * 候选的生命周期（生成 / 去重 / 丢弃）与协作样本强相关，与题库无关。
 * 只有 {@code accept} 那一步才推到 free-eval 写入 {@code ai_eval_cases}。
 */
@Data
@Document("ai_quality_candidates")
public class AiQualityCandidate {

    public static final String STATUS_CANDIDATE = "candidate";
    public static final String STATUS_ACCEPTED = "accepted";
    public static final String STATUS_REJECTED = "rejected";

    @Id
    private String id;

    /** 来源样本（回溯到具体那一次协作） */
    @Indexed
    private String sampleId;

    /**
     * 来源页面。
     * <p>
     * <b>为什么它必须单独存一份</b>：一个页面最多只该对应一道题。
     * 原来判重只看 {@code promptHash}（题面文字），于是「同一页面 + 改一下题面措辞」
     * 就会生成第二条候选、再进题库一次 —— 题库里同一页面出现两道题，
     * 评测时重复消耗，通过率还被重复计入。
     * <p>
     * 也不能靠 {@code sampleId} 反查：样本会被清理（比如早期误判成手搭的那批），
     * 反查会得到悬空引用（实测 4 条候选的 sampleId 全部指向已删样本）。
     * 所以 pageId 要作为候选自己的字段留下来。
     */
    @Indexed
    private String pageId;

    /** 需求原文的指纹：同一需求反复编辑只出一条候选 */
    @Indexed
    private String promptHash;

    private String name;

    private String category;

    private String scene;

    private Long moduleId;

    /** 需求原文（题面） */
    private String prompt;

    /** 派生出的 expect（JSON 串） */
    private String derivedExpectJson;

    /** 每条断言的人话解释（JSON 串） */
    private String derivedNotesJson;

    /**
     * 需要人确认的键（数量类）。
     * <p>
     * "观测到 5 列"和"要求 5 列"是两件事，所以这些键要标出来让审核的人看一眼。
     */
    private String needsConfirmJson;

    /** 派生没能做成的部分及原因 */
    private String gapsJson;

    /** 改动摘要，如「人删掉了 Button；人补上了 Pagination」 */
    private String diffSummary;

    /** 改动规模：候选排序用，越大越值得看 */
    private int magnitude;

    /** 页面上给人看的对比：AI 初稿的组件 vs 最终版的组件 */
    private String aiTypesJson;

    private String finalTypesJson;

    @Indexed
    private String status;

    private String rejectReason;

    /** accept 后落进题库的题目 id */
    private String caseId;

    private LocalDateTime createdAt;

    private LocalDateTime decidedAt;

    private String decidedBy;
}

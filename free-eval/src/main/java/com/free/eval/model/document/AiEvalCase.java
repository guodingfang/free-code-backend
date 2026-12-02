package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 一道评测题。
 * <p>
 * <b>为什么从 {@code ai_eval_case_sets.samplesJson} 拆出来</b>：
 * <ul>
 *   <li>改一道题要重写整个 10KB 文档 —— 两个人同时改两道题会互相覆盖；</li>
 *   <li>无法单独统计「哪道题永远通过」—— 那需要按题聚合结果，而题目埋在 JSON 串里；</li>
 *   <li>无法单独启用/禁用某道题。</li>
 * </ul>
 *
 * <h3>三道可追溯字段</h3>
 * 一条题必须能说清"它凭什么这么要求"：
 * <ul>
 *   <li>{@code source}：这题是手写的、从真实样本派生的、还是人手动登记的；</li>
 *   <li>{@code provenanceJson}：派生的话，是哪条样本、哪条候选；</li>
 *   <li>{@code expectNotesJson}：**每一条断言**为什么这么写（如「AI 初稿有 3 个 Button，人删光了」）。</li>
 * </ul>
 * 缺了第三项，半年后就没人知道这条断言是拍的还是有依据的。
 */
@Data
@Document("ai_eval_cases")
public class AiEvalCase {

    // ---------------------------------------------------------------- source

    /** 从真实协作样本派生（主力来源） */
    public static final String SOURCE_SAMPLE = "sample";
    /** 人手动登记（手搭页面，没有 AI 初稿） */
    public static final String SOURCE_MANUAL = "manual";

    // ---------------------------------------------------------------- status

    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_DISABLED = "disabled";

    @Id
    private String id;

    /** 属于哪个题库版本 */
    @Indexed
    private String setVersion;

    /** active / disabled */
    @Indexed
    private String status;

    private String name;

    /** 分类，人可改；用于按场景看通过率 */
    private String category;

    /** 场景码（page_generate / page_modify / page_generate_from_plan） */
    private String scene;

    private Long moduleId;

    /** 需求原文 —— 一道题的"题面" */
    private String prompt;

    /** expect 的 JSON 串（见 ExpectKeys 的键集） */
    private String expectJson;

    /**
     * 每条断言的人话解释：{@code {"forbiddenTypes": "AI 初稿有 3 个 Button，最终版全删"}}。
     * <p>
     * 审核和复盘都靠它。没有它，"为什么这题要求不要 Button"就无从查起。
     */
    private String expectNotesJson;

    /** sample / manual */
    private String source;

    /** {sampleId, candidateId} —— 派生链路的回溯 */
    private String provenanceJson;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    private String createdBy;
}

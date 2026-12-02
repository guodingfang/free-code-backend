package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 题库版本（只存版本元数据，题目在 {@link AiEvalCase}）。
 * <p>
 * <b>为什么从「整份用例集一个文档」改成拆表</b>：
 * 原来是 {@code samplesJson} 一坨 10KB 的 JSON。三个直接后果：
 * <ul>
 *   <li>改一道题要重写整个文档 —— 两个人同时改两道题互相覆盖；</li>
 *   <li>无法单独统计「哪道题永远通过」—— 那需要按题聚合结果，而题目埋在 JSON 串里；</li>
 *   <li>无法单独启用/禁用某道题。</li>
 * </ul>
 * 拆开后每题一个文档，健康度可以 Mongo 聚合。
 *
 * <h3>版本仍然是一个整体</h3>
 * {@code version} 是"这一版题库"的身份。题目带 {@code setVersion} 归属，
 * 切换生效版本时只改这里的 {@code active}，题目本身不动 —— 所以历史 run 仍能对上当时的题。
 */
@Data
@Document(collection = "ai_eval_case_sets")
public class AiEvalCaseSet {

    @Id
    private String id;

    /** 题库版本，如 {@code v1-2026-12-02}；同一版本重复创建视为覆盖 */
    @Indexed(unique = true)
    private String version;

    /** 这一版要衡量什么 */
    private String purpose;

    /** 执行环境说明（前端地址、账号提示等）；仅作说明，不含真实凭据 */
    private String environmentJson;

    /** 判定口径说明 */
    private String judgingJson;

    /** 已知缺口：明确"这些情况不算 bug"，避免反复当回归处理 */
    private String knownGapsJson;

    /** 冗余计数（避免每次列表都 count 一次 ai_eval_cases） */
    private Integer caseCount;

    /**
     * 当前生效版本。同一时刻只应有一个 true —— 由服务层保证，
     * 不用唯一索引是因为「切换生效」需要先把旧的置 false 再置新的，唯一索引会让中间态失败。
     */
    @Indexed
    private Boolean active;

    private String importedBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}

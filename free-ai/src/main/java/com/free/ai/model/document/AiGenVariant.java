package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 自动演进变体：一段「可以被采纳并注入 prompt」的附加指令。
 * <p>
 * 为什么做成变体而不是直接改 prompt 文件：改 prompt 是全局、不可回滚、不能 A/B 的；
 * 变体有状态机（draft → testing → adopted / rejected / retired）、有基线/候选指标对照，
 * 出问题能一键退回（{@code ai.variants.enabled=false} 或把变体置 retired）。
 * <p>
 * 候选**不由 LLM 自由生成**：模板化产生，内容可读、可审、可 diff ——
 * 自由生成的规则一旦错了会污染后续所有生成。
 */
@Data
@Document(collection = "ai_gen_variants")
public class AiGenVariant {

    @Id
    private String id;

    /** 作用范围：PROMPT_FRAGMENT（附加指令）/ CONTRACT_HINT（组件类型提示） */
    private String scope;

    /** 注入内容（一段中文指令或短提示），A/B 前后都用它 */
    private String content;

    /** draft / testing / adopted / rejected / retired */
    @Indexed
    private String status;

    /** 产生这条候选的依据（如「G01 连续 3 次 maxChartGrids 超限」），便于回溯 */
    private String reason;

    /** 基线指标：{errorCount, warningCount, caseCount} */
    private String baselineMetricJson;

    /** 候选指标：同上 */
    private String candidateMetricJson;

    /** delta：{errorDelta, warningDelta}，正数表示候选更好 */
    private String deltaJson;

    /** 采纳后的版本号，便于回溯「第几版开始生效」 */
    private Integer version;

    private String decidedBy;

    private LocalDateTime createdAt;

    private LocalDateTime decidedAt;

    private LocalDateTime lastEvaluatedAt;
}

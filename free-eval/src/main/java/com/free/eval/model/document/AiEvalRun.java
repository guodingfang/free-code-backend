package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 一次 live 评测基线的发布记录（漂移看板的数据源）。
 * <p>
 * 为什么不只读磁盘目录：jar / 容器部署时进程工作目录里没有 {@code docs/eval/live}，
 * 只靠 {@code ai.eval.live-root} 会导致每个环境都要记得挂卷，漏配就一直空白。
 * 因此 {@code run-p2-generation-eval.mjs} 跑完把结果 POST 上来落 Mongo，看板优先读库；
 * 库里没有时才回落磁盘（兼容历史 run 与本地开发）。
 * <p>
 * {@code payloadJson} 原样保存评测产物（schema / apply / gate / drift / cases 五段），
 * 与磁盘目录的布局一一对应，读取时用同一套构建逻辑产出同样的响应形状。
 */
@Data
@Document(collection = "ai_eval_runs")
public class AiEvalRun {

    @Id
    private String id;

    /** 与 live 目录名一致，如 2026-11-17-144043 */
    @Indexed(unique = true)
    private String runId;

    /** 由产物里的 generatedAt 归一化为 ISO-8601 UTC；缺失时取发布时刻。用于排序与 latest。 */
    @Indexed
    private LocalDateTime generatedAt;

    private String publishedBy;

    private LocalDateTime publishedAt;

    /** {schema, apply, gate, drift, cases}，见 EvalRunPublishDTO */
    private String payloadJson;
}

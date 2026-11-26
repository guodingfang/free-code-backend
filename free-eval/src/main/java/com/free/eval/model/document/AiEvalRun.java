package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 一次评测的结果记录（可用率回归与看板的数据源）。
 * <p>
 * 只读库里、不读磁盘：jar / 容器部署时进程工作目录里没有评测产物目录，
 * 靠挂卷意味着每个环境都要记得配，漏配就一直空白。
 * <p>
 * 写入方是 free-eval 自己的执行器（{@code EvalExecutorService}），一次 run 一条。
 * {@code payloadJson} 的结构（见 {@code buildPayload}）：
 * <pre>
 * schema: { total, passed, usable, usableRate, metricVersion,
 *           observationGaps, generatedAt, cases[] }
 * </pre>
 * cases[] 每项含 {@code id / usable / schemaValid / failed / observations /
 * failedHardChecks / renderStatus}。历史上的 {@code apply / gate / drift} 三段
 * 随结构漂移一起删除，不要再按老结构解析。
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

    /** 评测产物 JSON，结构见类注释 */
    private String payloadJson;
}

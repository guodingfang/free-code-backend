package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 评测结构基线：一次 run 里每个用例产出的 PageSchema 快照。
 * <p>
 * 为什么不塞进 {@code ai_eval_runs}：一份 schema 十几到几十 KB，11 条就上百 KB，
 * 而看板列表只需要指标。拆开之后 runs 保持轻量，基线只在做漂移比对时按需取。
 * <p>
 * 为什么要有这东西：漂移比对需要「上一次的结构」作为对照。原先它存在磁盘目录
 * （{@code docs/eval/live/<run>/schemas/}），而那个路径是**相对进程工作目录**解析的，
 * {@code java -jar} 从仓库根启动就指到仓库外，于是前端看板永远读不到基线。
 * 落库之后基线跟运行目录解耦，部署机不挂卷也能比对。
 * <p>
 * {@code schemasJson} 存的是 {@code {caseId: PageSchema}} 的 JSON 字符串
 * （Spring Data 不能直接映射 {@code ObjectNode}，见 {@code AiEvalCaseSet} 的说明）。
 */
@Data
@Document(collection = "ai_eval_baselines")
public class AiEvalBaseline {

    @Id
    private String id;

    /** 对应 ai_eval_runs 的 runId，便于两边对得上 */
    @Indexed(unique = true)
    private String runId;

    /** 用例集版本，避免拿不同版本的用例做漂移比对 */
    private String caseSetVersion;

    /** 该 run 的生成时间（ISO 字符串，原样保留脚本给的值） */
    private String generatedAt;

    /** {caseId: PageSchema} 的 JSON 字符串 */
    private String schemasJson;

    private Integer caseCount;

    private String savedBy;

    private LocalDateTime createdAt;
}

package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 评测结构基线：一次 run 里每个用例产出的 PageSchema 快照。
 * <p>
 * ⚠️ 漂移比对已删除（2026-11-26），本集合现在**只服务于能力规则的 dry-run**：
 * 用真实历史 schema 试跑规则，看「改了这条规则会影响几条用例」。
 * 不要再把它当"当前基线"用，也不要在它之上重建漂移逻辑 ——
 * 可用率回归（{@code /api/ai/eval/regression/*}）不需要基线快照。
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

    /**
     * 本次是**子集运行**时，合并进来的上一份基线的 runId；全量运行为 null。
     * <p>
     * 为什么需要记：子集跑只产出几条 schema，直接整体替换会把其余用例的比对基准抹掉
     * （历史上用 {@code --only=P2-G09} 调试，把 11 条基线覆盖成了 1 条，漂移结论从此不可用）。
     * 现在改为按 caseId 合并，这个字段让"这份基线是从哪份合过来的"可追溯。
     */
    private String mergedFromRunId;

    private String savedBy;

    private LocalDateTime createdAt;
}

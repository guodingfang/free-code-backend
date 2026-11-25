package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 评测用例集（黄金集）。
 * <p>
 * 为什么整份存一个文档而不是按用例拆表：它天然是**一份带版本的用例集**
 * （version / purpose / judging 口径 / knownGaps 与用例同为整体），
 * 拆成行会失去「这一版用例长什么样」的完整性；而且总量只有十几 KB，
 * 一次读全比逐条查询快得多。
 * <p>
 * 存库的动机不是"喜欢 Mongo"，而是之前它只能被本地脚本读 ——
 * 前端看不到有哪些用例、改一次要改文件加提交，等于**死数据**。
 * 进库后前端能查、脚本能从 API 拉（文件作离线兜底），也能对比两版差异。
 * <p>
 * ⚠️ 结构化 JSON 一律存成 {@code String}（如 {@link #samplesJson}），
 * 不直接声明 {@code JsonNode} 字段：Spring Data 映射 {@code ObjectNode} 时会尝试
 * 用无参构造实例化它，而 Jackson 的节点类没有无参构造，启动/读取阶段直接抛
 * {@code MappingInstantiationException}。仓库既有 {@code AiEvalRun.payloadJson} 也是这个约定。
 */
@Data
@Document(collection = "ai_eval_case_sets")
public class AiEvalCaseSet {

    @Id
    private String id;

    /** 用例集版本，如 {@code p2-2026-11-21}；同一版本重复导入视为覆盖 */
    @Indexed(unique = true)
    private String version;

    /** 这份用例集要衡量什么（原样保留文件里的说明，便于评审时对口径） */
    private String purpose;

    /** 执行环境说明（前端地址、账号提示等）；仅作说明，不含真实凭据 */
    private String environmentJson;

    /** 判定口径说明 */
    private String judgingJson;

    /** 已知缺口：明确"这些情况不算 bug"，避免反复当回归处理 */
    private String knownGapsJson;

    /** 用例数组，结构同 p2-generation-golden-set.json 的 samples */
    private String samplesJson;

    private Integer sampleCount;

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

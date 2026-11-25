package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 能力断言规则（L3）：把「需求能力标签」映射成「结构检查」。
 * <p>
 * 这是把资源名赶出判据的关键一层。原来的用例写成：
 * <pre>
 * requiredApis: [{urlContains: "/neMediumLongPositionOverview/sum"}],
 * requiredFields: ["allElectricityCharge"], requiredMetrics: ["REV_TOTAL_FEE"]
 * </pre>
 * 结果是：接口改名、字段调整、字典换码，用例立刻"失败"，但页面其实没变差。
 * 换一个业务模块跑，全部用例按构造失败——那不是质量下降，是判据绑死了资源名。
 * <p>
 * 改成能力标签后：
 * <pre>
 * capabilities: ["filter", "kpi", "trend", "table", "pagination"]
 * </pre>
 * 规则里只出现**平台组件类型与结构关系**（这两样比业务资源稳定一个数量级）。
 * <p>
 * {@code rulesJson} 存 {@code {capability: {checks: [{verb, ...}]}}}，
 * 动词实现留在代码里（{@code CapabilityRuleEngine}）：库只存"判什么"，不存"怎么判"。
 */
@Data
@Document(collection = "ai_eval_capability_rules")
public class AiEvalCapabilityRule {

    @Id
    private String id;

    /** 版本号，随规则变更递增；评测结果里记下它，历史结论才可复现 */
    @Indexed(unique = true)
    private String version;

    /** 同一时刻只有一份生效 */
    private Boolean active;

    /** {capability: {checks: [{verb, ...params}]}} 的 JSON 字符串 */
    private String rulesJson;

    private String note;

    private String updatedBy;

    private LocalDateTime updatedAt;

    private LocalDateTime createdAt;
}

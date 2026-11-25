package com.free.eval.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * 能力断言规则（L3）的存取与试跑。
 * <p>
 * 为什么必须有「试跑」：规则一旦进库，改错一条就要等下次跑完 11 条生成
 * （半小时 + 烧 token）才暴露。试跑拿历史基线里的 schema 直接求值，
 * **零 token、秒级返回**，能看到"这条改动会影响哪几条历史结果"。
 * 没有它，规则只敢由开发改；有了它，才敢交给质量负责人自己配。
 */
public interface EvalCapabilityRuleService {

    /** 当前生效规则（库为空时给内置兜底，source=mongo|bootstrap） */
    Map<String, Object> active();

    /** 版本列表（不含 rules 明细，避免响应过大） */
    List<Map<String, Object>> versions();

    /**
     * 保存一份规则。
     *
     * @param body {version, rules:{capability:{checks:[...]}}, note?, activate?}
     *             保存前会校验：动词必须在白名单、capacity 名不能为空
     */
    Map<String, Object> save(Map<String, Object> body, String username);

    /** 切换生效版本 */
    Map<String, Object> activate(String version, String username);

    /**
     * 试跑：拿历史基线里的 schema 求值，不调模型。
     *
     * @param body {version?（默认生效版）, baselineRunId?（默认最新基线）, capabilities?
     *              （默认取自用例集每个用例的 capabilities）}
     * @return {baselineRunId, cases:[{caseId, before, after, changed, capabilities, checks}], affected}
     */
    Map<String, Object> dryRun(Map<String, Object> body);

    /** 解析某版本规则为 JsonNode，供 runner/试跑复用 */
    JsonNode rulesOf(String version);
}

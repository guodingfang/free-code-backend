package com.free.ai.service;

import com.free.ai.model.document.AiQualityItem;

import java.util.List;
import java.util.Map;

/**
 * 质量改进项台账：列表、创建、裁决、预览、统计。
 * <p>
 * 「预览」是这个模块最重要的一个端点：它让人在**生效前**看到"这次到底会注入哪几句"。
 * 没有它，任何"自动学到的东西"都只能靠信任；而这个系统的信任成本极高 ——
 * 一条错项会跟着每一次生成，看板却完全看不出来。
 */
public interface ItemService {

    List<Map<String, Object>> list(String status, String type, String source);

    Map<String, Object> stats();

    Map<String, Object> detail(String id);

    /**
     * 手动新增。
     * <p>
     * 与自动项的四点不同：不需要证据、**直接 active**（人明确要的）、
     * 正文永不被打磨器覆盖、**永不自动退役**。
     */
    AiQualityItem create(Map<String, Object> body, String username);

    /** 编辑正文与投递配置（仅 pending 与 manual 的 active 允许） */
    AiQualityItem update(String id, Map<String, Object> body, String username);

    /**
     * 裁决。
     *
     * @param action activate / retire / ignore
     * @param text   可选；给 {@code activate} 时若原正文为空则必填
     */
    AiQualityItem decide(String id, String action, String text, String reason, String username);

    /** 批量裁决：**不整体回滚**，逐条返回结果，单条失败不影响其余 */
    Map<String, Object> decideBatch(List<String> ids, String action, String username);

    /**
     * 物理删除一条记忆（不可恢复）。
     * <p>
     * 与 {@code retire} 不同：retire 保留记录并可复活，delete 直接从台账移除。
     * 历史生成埋点里仍会留下该 id，{@code /usages} 会显示「（已删除）」占位，不会丢命中记录。
     * 自动挖掘项被删除后，若证据仍然存在，下一轮挖掘可能重新生成同 dedupKey 的项。
     *
     * @return {@code {id, deleted: true}}；项不存在抛 {@link IllegalArgumentException}
     */
    Map<String, Object> delete(String id, String username);

    /** 批量物理删除：**不整体回滚**，逐条返回结果，单条失败不影响其余 */
    Map<String, Object> deleteBatch(List<String> ids, String username);

    /**
     * 预览：给定场景与需求，返回「这次真的会注入什么」。
     * <p>
     * 与真实注入走**同一套装配代码**（含段内配额与总预算），只是不写库、不计数。
     * 早先预览是自己算的，会说"3 条 166 字"而实际只进 2 条 ——
     * 一个会说谎的预览比没有预览更糟：人会按它判断"我这条到底进没进"。
     *
     * @param itemId 可选：给了就额外返回「这一条为什么进/没进」的逐闸门解释
     */
    Map<String, Object> preview(String layer, String scene, String message,
                                Object pageSchema, String itemId);

    /** 某一层当前生效的项（只给 id 与正文）；供 Agent 拉 reason 层用 */
    List<Map<String, Object>> activeForLayer(String layer);

    /** 立即跑一轮挖掘 */
    Map<String, Object> refresh(int days);
}

package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.semantic.ItemSelector;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 项台账：状态机、正文闸门、批量裁决。
 * <p>
 * 这里每条约束都对应一次真实故障：
 * <ul>
 *   <li>「正文必须可读」—— 一道全是 {@code ?} 的变体被自动采纳后污染了每一次生成；</li>
 *   <li>「activate 必须有正文」—— 没有正文的采纳等于什么都没发生，而状态显示"生效中"；</li>
 *   <li>「批量不整体回滚」—— 逐条失败往往是状态已变，整批回滚会让人白点一次。</li>
 * </ul>
 */
class ItemServiceTest {

    private final AiQualityItemRepository repository = mock(AiQualityItemRepository.class);
    private final com.free.ai.service.ItemMinerService miner =
            mock(com.free.ai.service.ItemMinerService.class);
    private final ItemSelector selector = mock(ItemSelector.class);
    private final com.free.ai.semantic.AssetGateway assetGateway =
            mock(com.free.ai.semantic.AssetGateway.class);
    private final AiJson aiJson = new AiJson();
    private final AiProperties properties = new AiProperties();

    private final Map<String, AiQualityItem> store = new HashMap<>();

    private ItemServiceImpl service() {
        // 用一个内存 Map 模拟仓储：比逐条 stub 更能反映真实读回形态
        when(repository.findById(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        when(repository.findByDedupKey(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        doAnswer(inv -> {
            AiQualityItem item = inv.getArgument(0);
            if (item.getId() == null) {
                item.setId("id-" + (store.size() + 1));
            }
            store.put(item.getId(), item);
            return item;
        }).when(repository).save(any(AiQualityItem.class));
        return new ItemServiceImpl(repository, miner, selector, assetGateway, aiJson, properties);
    }

    private AiQualityItem seed(String id, String status, String source, String text,
                               List<String> layers) {
        AiQualityItem item = new AiQualityItem();
        item.setId(id);
        item.setType(AiQualityItem.TYPE_RULE);
        item.setStatus(status);
        item.setSource(source);
        item.setText(text);
        item.setLayers(layers);
        item.setAppliesTo(List.of("page_generate"));
        item.setVersion(1);
        item.setCreatedAt(LocalDateTime.now());
        store.put(id, item);
        return item;
    }

    private static Map<String, Object> body(Object... pairs) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            body.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return body;
    }

    // ------------------------------------------------------------------ 手动新增

    @Test
    void manualItemIsDirectlyActive() {
        ItemServiceImpl service = service();
        AiQualityItem item = service.create(
                body("text", "页面里的指标卡最多四张，超过四张请用 Tabs 分组。"), "admin");

        // 人明确要的东西没有"待处理"这一步
        assertThat(item.getStatus()).isEqualTo(AiQualityItem.STATUS_ACTIVE);
        assertThat(item.getSource()).isEqualTo(AiQualityItem.SOURCE_MANUAL);
        // 正文 26 字 → 单句档
        assertThat(item.getType()).isEqualTo(AiQualityItem.TYPE_RULE);
        // 人写的默认 kind=REQUIREMENT（额外要求）→ plan+act：
        // 组件组合在规划那一步就定死了，只进 act 会让"最多四张卡"在规划阶段失效
        assertThat(item.getKind()).isEqualTo(AiQualityItem.KIND_REQUIREMENT);
        assertThat(item.getLayers())
                .containsExactly(AiQualityItem.LAYER_PLAN, AiQualityItem.LAYER_ACT);
        assertThat(item.getDecidedBy()).isEqualTo("admin");
        verify(selector).invalidate();
    }

    /**
     * ★ {@code type} 由**长度推导**，不由调用方选。
     * <p>
     * 它只影响长度上限、默认投递层、埋点分组，全是形式层面的事；
     * 让人选等于逼他在"我这条 150 字该算哪类"上做无意义的判断，
     * 选错的后果是挂错段落标题。传上来的 {@code type} 一律被忽略。
     */
    @Test
    void typeIsDerivedFromLengthAndCallerCannotOverride() {
        ItemServiceImpl service = service();
        // 短 → RULE
        assertThat(service.create(body("text", "指标卡最多四张。"), "admin").getType())
                .isEqualTo(AiQualityItem.TYPE_RULE);
        // 长 → VARIANT，即使调用方声明 RULE
        String longText = "这是一条很长的规则说明文字".repeat(20) + "。";
        assertThat(service.create(
                body("type", "RULE", "text", longText), "admin").getType())
                .isEqualTo(AiQualityItem.TYPE_VARIANT);
        // 超过 2000 字才真的报错
        String tooLong = "超长内容".repeat(600);
        assertThatThrownBy(() -> service.create(body("text", tooLong), "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("上限");
    }

    /**
     * 段落由 {@code kind} 决定，不由 type。
     * <p>
     * 一条 150 字的平台缺陷，长度上会变成 VARIANT，但它讲的仍是"别碰这个坑" ——
     * 所以 kind 要能单独声明，投递层也跟着 kind 走（契约类只进 act）。
     */
    @Test
    void kindDrivesSectionAndLayersIndependentlyOfLength() {
        // 明确超过 200 字，逼 type 跨到 VARIANT
        String longDefect = "ChartPro 的 legendPosition 这个属性在组件契约里并不存在，不要写它；"
                + "需要同类效果请改用契约里已经声明过的属性，比如 title、subtext、tooltip。"
                + "如果你确实需要控制图例位置，请先把需求反馈给平台维护方补充契约，"
                + "而不是自行发明属性名，因为校验器会直接判 PROP_TYPE 错误，"
                + "而这类错误会跟着每一次生成反复出现，改起来要动所有历史页面的写法。"
                + "补充说明：图例相关的能力目前在契约里只覆盖显示与否，位置由主题统一决定。";
        assertThat(longDefect.length()).isGreaterThan(200);

        AiQualityItem item = service().create(
                body("kind", "UNKNOWN_PROP", "text", longDefect), "admin");

        // 长度跨档 → VARIANT；但 kind 仍是契约类 → 只进 act（规划不写 props）
        assertThat(item.getType()).isEqualTo(AiQualityItem.TYPE_VARIANT);
        assertThat(item.getKind()).isEqualTo(AiQualityItem.KIND_UNKNOWN_PROP);
        assertThat(item.getLayers()).containsExactly(AiQualityItem.LAYER_ACT);
        assertThat(com.free.ai.semantic.AssetGateway.isDefect(item)).isTrue();
    }

    /** 未知 kind 兜底成 REQUIREMENT：不能让人用一个拼错的字符串绕过语义 */
    @Test
    void unknownKindFallsBackToRequirement() {
        AiQualityItem item = service().create(
                body("kind", "WHATEVER_XX", "text", "指标卡最多四张。"), "admin");
        assertThat(item.getKind()).isEqualTo(AiQualityItem.KIND_REQUIREMENT);
        assertThat(com.free.ai.semantic.AssetGateway.isDefect(item)).isFalse();
    }

    /** 正文必须可读：一串 {@code ?} 长度够但注入后是噪声 */
    @Test
    void rejectsUnreadableText() {
        assertThatThrownBy(() -> service().create(body("text", "?????????????"), "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("可读");
    }

    @Test
    void rejectsEmptyText() {
        assertThatThrownBy(() -> service().create(body("title", "只有标题"), "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能为空");
    }

    // ------------------------------------------------------------------ 裁决

    @Test
    void activateRequiresText() {
        seed("p1", AiQualityItem.STATUS_PENDING, AiQualityItem.SOURCE_AUTO_SUGGESTION,
                null, List.of(AiQualityItem.LAYER_ACT));
        assertThatThrownBy(() -> service().decide("p1", "activate", null, null, "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("正文");
    }

    /** 采纳时可以同时补正文：这是「建议 → 可注入」的正常路径 */
    @Test
    void activateWithTextFillsItAndActivates() {
        seed("p1", AiQualityItem.STATUS_PENDING, AiQualityItem.SOURCE_AUTO_SUGGESTION,
                null, List.of(AiQualityItem.LAYER_ACT));
        AiQualityItem item = service().decide("p1", "activate",
                "表格列要覆盖明细字段，不要只用一列。", "人工补齐", "admin");

        assertThat(item.getStatus()).isEqualTo(AiQualityItem.STATUS_ACTIVE);
        assertThat(item.getText()).contains("表格列");
        assertThat(item.getActivatedAt()).isNotNull();
        assertThat(item.getDecidedBy()).isEqualTo("admin");
    }

    @Test
    void retireRecordsReason() {
        seed("a1", AiQualityItem.STATUS_ACTIVE, AiQualityItem.SOURCE_AUTO_METRIC,
                "ChartPro 的 grids 必须是 array。", List.of(AiQualityItem.LAYER_ACT));
        AiQualityItem item = service().decide("a1", "retire", null, "误报", "admin");

        assertThat(item.getStatus()).isEqualTo(AiQualityItem.STATUS_RETIRED);
        assertThat(item.getRetiredReason()).isEqualTo("误报");
        assertThat(item.getRetiredAt()).isNotNull();
    }

    /**
     * 已停用的**可以**复活。
     * <p>
     * 一开始我把它禁掉了，理由是"要留下为什么退役的记录"，但这理由站不住：
     * <ol>
     *   <li>{@code effect-regression} 是机器按 30 个样本的相关性自动停的，完全可能误判，
     *       而人没有入口纠正 —— 违背"最终由人决定"；</li>
     *   <li>{@code dedupKey} 是稳定的，挖掘器再次命中只刷新证据、不动 status，
     *       所以"重新挖取"根本不会复活它。</li>
     * </ol>
     * 现在改成允许复活 + 重置观测窗口 + 写 history。
     */
    @Test
    void retiredCanBeRevived() {
        AiQualityItem seeded = seed("r1", AiQualityItem.STATUS_RETIRED,
                AiQualityItem.SOURCE_AUTO_METRIC,
                "ChartPro 的 grids 必须是 array。", List.of(AiQualityItem.LAYER_ACT));
        seeded.setRetiredAt(LocalDateTime.now().minusDays(3));
        seeded.setRetiredReason("effect-regression");
        seeded.setVerdict(AiQualityItem.VERDICT_WORSE);
        seeded.setEffectiveStreak(2);
        seeded.setEffectSamples(40);
        seeded.setBaselineRate(0.1);
        seeded.setEffectRate(0.5);

        AiQualityItem item = service().decide("r1", "activate", null, null, "admin");

        assertThat(item.getStatus()).isEqualTo(AiQualityItem.STATUS_ACTIVE);
        assertThat(item.getRetiredReason()).isNull();
        assertThat(item.getRetiredAt()).isNull();
        // 观测窗口必须重置：不重置的话旧基线会让它第二天又被机器停掉，变成人和机器拉锯
        assertThat(item.getActivatedAt()).isAfter(LocalDateTime.now().minusMinutes(1));
        assertThat(item.getVerdict()).isEqualTo(AiQualityItem.VERDICT_PENDING);
        assertThat(item.getEffectiveStreak()).isZero();
        assertThat(item.getEffectSamples()).isZero();
        assertThat(item.getBaselineRate()).isNull();
        assertThat(item.getEffectRate()).isNull();
        // 复活次数与审计
        assertThat(item.getRevivedCount()).isEqualTo(1);
        assertThat(item.getLastRevivedBy()).isEqualTo("admin");
        assertThat(item.getHistory())
                .anyMatch(row -> "revived".equals(row.get("event")))
                .anyMatch(row -> String.valueOf(row.get("reason")).contains("effect-regression"));
    }

    /**
     * {@code graduated} 是唯一不允许复活的：它已经固化进 {@code system.md}，
     * 再启用会同时走 prompt 文件与动态注入两条通道，模型会把重复的话当成两条要求。
     */
    @Test
    void graduatedCannotBeRevived() {
        AiQualityItem seeded = seed("g1", AiQualityItem.STATUS_RETIRED,
                AiQualityItem.SOURCE_AUTO_METRIC,
                "ChartPro 的 grids 必须是 array。", List.of(AiQualityItem.LAYER_ACT));
        seeded.setRetiredReason("graduated");

        assertThatThrownBy(() -> service().decide("g1", "activate", null, null, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("graduated")
                .hasMessageContaining("system.md");
    }

    /** 停用再复活，history 要同时留下两条，不能互相覆盖 */
    @Test
    void historyKeepsBothRetireAndRevive() {
        ItemServiceImpl service = service();
        AiQualityItem item = service.create(
                body("text", "页面里的指标卡最多四张，超过四张请用 Tabs 分组。"), "admin");
        service.decide(item.getId(), "retire", null, "误报", "admin");
        service.decide(item.getId(), "activate", null, null, "admin");

        assertThat(item.getHistory())
                .extracting(row -> row.get("event"))
                .containsExactly("activated", "retired", "revived");
    }

    /** canActivate 由后端算好，别让页面自己拼状态规则（否则按钮可点但接口报 1200） */
    @Test
    void canActivateIsComputedByBackend() {
        seed("a1", AiQualityItem.STATUS_ACTIVE, AiQualityItem.SOURCE_MANUAL,
                "指标卡最多四张。", List.of(AiQualityItem.LAYER_ACT));
        AiQualityItem pendingEmpty = seed("p1", AiQualityItem.STATUS_PENDING,
                AiQualityItem.SOURCE_AUTO_SUGGESTION, null, List.of(AiQualityItem.LAYER_ACT));
        AiQualityItem graduated = seed("g1", AiQualityItem.STATUS_RETIRED,
                AiQualityItem.SOURCE_AUTO_METRIC, "某条已固化的规则。",
                List.of(AiQualityItem.LAYER_ACT));
        graduated.setRetiredReason("graduated");
        AiQualityItem retired = seed("r1", AiQualityItem.STATUS_RETIRED,
                AiQualityItem.SOURCE_AUTO_METRIC, "某条被停用的规则。",
                List.of(AiQualityItem.LAYER_ACT));

        assertThat(service().detail("a1").get("canActivate")).isEqualTo(false);   // 已在生效
        assertThat(service().detail("p1").get("canActivate")).isEqualTo(false);   // 没有正文
        assertThat(service().detail("g1").get("canActivate")).isEqualTo(false);   // graduated
        assertThat(service().detail("r1").get("canActivate")).isEqualTo(true);    // 可复活
        assertThat(service().detail("p1").get("cannotActivateReason"))
                .asString().contains("正文");
    }

    @Test
    void ignoreOnlyWorksOnPending() {
        seed("a2", AiQualityItem.STATUS_ACTIVE, AiQualityItem.SOURCE_AUTO_METRIC,
                "TablePro 没有 showPagination 这个属性。", List.of(AiQualityItem.LAYER_ACT));
        assertThatThrownBy(() -> service().decide("a2", "ignore", null, null, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("待处理");
    }

    @Test
    void unknownActionListsSupportedOnes() {
        seed("a3", AiQualityItem.STATUS_PENDING,  AiQualityItem.SOURCE_AUTO_METRIC,
                "TablePro 没有 showPagination 这个属性。", List.of(AiQualityItem.LAYER_ACT));
        assertThatThrownBy(() -> service().decide("a3", "adopt", null, null, "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("activate / retire / ignore");
    }

    @Test
    void decideOnMissingItemReportsNotFound() {
        assertThatThrownBy(() -> service().decide("nope", "activate", "正文内容足够长。", null, "a"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不存在");
    }

    // ------------------------------------------------------------------ 批量

    /**
     * 批量**不整体回滚**：逐条结果，单条失败不影响其余。
     * <p>
     * 这里三条里只有 b3 不存在会失败；b2 是 retired 但现在**允许复活**，
     * 所以它成功。之前 b2 会失败（那时禁止复活），改设计后断言跟着改 ——
     * 这不是"测试迁就实现"，而是设计变更本身的结果。
     */
    @Test
    void batchDecideDoesNotRollbackWholeBatch() {
        seed("b1", AiQualityItem.STATUS_PENDING, AiQualityItem.SOURCE_AUTO_METRIC,
                "ChartPro 的 grids 必须是 array。", List.of(AiQualityItem.LAYER_ACT));
        seed("b2", AiQualityItem.STATUS_RETIRED, AiQualityItem.SOURCE_AUTO_METRIC,
                "TablePro 没有 showPagination 这个属性。", List.of(AiQualityItem.LAYER_ACT));

        Map<String, Object> result = service().decideBatch(List.of("b1", "b2", "b3"), "activate", "admin");

        assertThat(result.get("total")).isEqualTo(3);
        assertThat(result.get("succeeded")).isEqualTo(2);
        assertThat(result.get("failed")).isEqualTo(1);
        assertThat(store.get("b1").getStatus()).isEqualTo(AiQualityItem.STATUS_ACTIVE);
        assertThat(store.get("b2").getStatus()).isEqualTo(AiQualityItem.STATUS_ACTIVE);
    }

    /** 批量里单条失败不会回滚已成功的那些 */
    @Test
    void batchFailureDoesNotUndoSuccessfulOnes() {
        seed("ok1", AiQualityItem.STATUS_PENDING, AiQualityItem.SOURCE_AUTO_METRIC,
                "ChartPro 的 grids 必须是 array。", List.of(AiQualityItem.LAYER_ACT));
        AiQualityItem graduated = seed("bad1", AiQualityItem.STATUS_RETIRED,
                AiQualityItem.SOURCE_AUTO_METRIC, "已固化的规则内容。",
                List.of(AiQualityItem.LAYER_ACT));
        graduated.setRetiredReason("graduated");

        Map<String, Object> result = service().decideBatch(List.of("ok1", "bad1"), "activate", "admin");

        assertThat(result.get("succeeded")).isEqualTo(1);
        assertThat(result.get("failed")).isEqualTo(1);
        assertThat(store.get("ok1").getStatus()).isEqualTo(AiQualityItem.STATUS_ACTIVE);
        assertThat(store.get("bad1").getStatus()).isEqualTo(AiQualityItem.STATUS_RETIRED);
    }

    // ------------------------------------------------------------------ 编辑

    /** 自动项的正文由挖掘器维护，人改了会被下次挖取覆盖 —— 所以不允许编辑 */
    @Test
    void cannotEditActiveAutoItem() {
        seed("a1", AiQualityItem.STATUS_ACTIVE, AiQualityItem.SOURCE_AUTO_METRIC,
                "ChartPro 的 grids 必须是 array。", List.of(AiQualityItem.LAYER_ACT));
        assertThatThrownBy(() -> service().update("a1", body("text", "改过的正文内容。"), "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("挖掘器");
    }

    @Test
    void canEditManualItemAndVersionBumps() {
        seed("m1", AiQualityItem.STATUS_ACTIVE, AiQualityItem.SOURCE_MANUAL,
                "指标卡最多四张。", List.of(AiQualityItem.LAYER_ACT));
        AiQualityItem item = service().update("m1", body("text", "指标卡最多六张。"), "admin");
        assertThat(item.getText()).isEqualTo("指标卡最多六张。");
        assertThat(item.getVersion()).isEqualTo(2);
    }

    /** 待处理的自动项可以改：它还没生效，改了没有副作用 */
    @Test
    void canEditPendingAutoItem() {
        seed("p1", AiQualityItem.STATUS_PENDING, AiQualityItem.SOURCE_AUTO_EVAL,
                "图表必须绑定数据来源。", List.of(AiQualityItem.LAYER_ACT));
        assertThat(service().update("p1", body("text", "图表与表格都必须绑定数据来源。"), "admin")
                .getText()).contains("表格");
    }

    // ------------------------------------------------------------------ 预览

    /** 预览必须**走真实装配流程**：条数与字符数来自 gateway 的真实产物，不是自己加总 */
    @Test
    void previewUsesRealAssemblyNotItsOwnSum() {
        AiQualityItem item = seed("a1", AiQualityItem.STATUS_ACTIVE,
                AiQualityItem.SOURCE_AUTO_METRIC, "会来这条规则必须遵守。",
                List.of(AiQualityItem.LAYER_ACT));
        when(selector.activeItems()).thenReturn(List.of(item));
        // gateway 真实返回：1 条、含标题共 60 字
        when(assetGateway.preview(anyString(), anyString(), any(), any(), any()))
                .thenReturn(new com.free.ai.semantic.AssetGateway.Bundle(
                        "[本平台已知缺陷]\n- 会来这条规则必须遵守。\n\n",
                        List.of("a1"), List.of(), List.of(), "hash", 60));

        Map<String, Object> result = service().preview(
                "act", "page_generate", "做一个页面", null, null);

        assertThat(result.get("count")).isEqualTo(1);
        // 60 是 gateway 给的（含标题），不是正文长度的 13
        assertThat(result.get("chars")).isEqualTo(60);
        assertThat(result.get("block")).asString().contains("[本平台已知缺陷]");
        // 预览不写库：它是"看一下"
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.never())
                .save(any(AiQualityItem.class));
    }

    /**
     * 给了 itemId 时要回答「这一条为什么没进」。
     * <p>
     * 这是"好像没生效"这类反馈的唯一解法：项显示生效中却没进 prompt，
     * 页面必须能说出是六道闸门里的哪一道没过。
     */
    @Test
    void previewExplainsWhyTargetItemWasSkipped() {
        seed("a1", AiQualityItem.STATUS_ACTIVE, AiQualityItem.SOURCE_AUTO_METRIC,
                "没被选中这条规则内容。", List.of(AiQualityItem.LAYER_ACT));
        when(selector.activeItems()).thenReturn(List.of());
        when(assetGateway.preview(anyString(), anyString(), any(), any(), any()))
                .thenReturn(com.free.ai.semantic.AssetGateway.Bundle.empty());
        when(selector.explain(any(), anyString(), anyString(), any(), any()))
                .thenReturn(List.of(
                        new ItemSelector.Gate("active", true, "生效中"),
                        new ItemSelector.Gate("layer", true, "投递层包含 act"),
                        new ItemSelector.Gate("scene", true, "场景白名单包含 page_generate"),
                        new ItemSelector.Gate("keyword", true, "关键词闸门通过"),
                        new ItemSelector.Gate("component", false,
                                "这条只对 ChartPro 生效，但当前页面里没有它"),
                        new ItemSelector.Gate("selected", false,
                                "前五道闸门都通过，但没排进前 5 条")));

        Map<String, Object> result = service().preview(
                "act", "page_generate", "做一个页面", null, "a1");

        @SuppressWarnings("unchecked")
        Map<String, Object> target = (Map<String, Object>) result.get("target");
        assertThat(target.get("id")).isEqualTo("a1");
        assertThat(target.get("injected")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> gates = (List<Map<String, Object>>) target.get("gates");
        assertThat(gates).hasSize(6);
        assertThat(gates.get(4).get("passed")).isEqualTo(false);
        assertThat(gates.get(4).get("detail")).asString().contains("ChartPro");
    }

    /** 不给 itemId 时不该多算一遍 explain（那是全量 select，有成本） */
    @Test
    void previewWithoutItemIdSkipsExplain() {
        when(selector.activeItems()).thenReturn(List.of());
        when(assetGateway.preview(anyString(), anyString(), any(), any(), any()))
                .thenReturn(com.free.ai.semantic.AssetGateway.Bundle.empty());

        Map<String, Object> result = service().preview(
                "act", "page_generate", "x", null, null);

        assertThat(result).doesNotContainKey("target");
        org.mockito.Mockito.verify(selector, org.mockito.Mockito.never())
                .explain(any(), anyString(), anyString(), any(), any());
    }

    /** 不给 scene 时按层推导：页面层默认 page_generate_from_plan（Agent 主路径） */
    @Test
    void previewDerivesDefaultSceneFromLayer() {
        when(selector.activeItems()).thenReturn(List.of());
        when(assetGateway.preview(anyString(), anyString(), any(), any(), any()))
                .thenReturn(com.free.ai.semantic.AssetGateway.Bundle.empty());

        assertThat(service().preview("plan", null, "x", null, null).get("scene"))
                .isEqualTo("page_plan");
        assertThat(service().preview("reason", null, "x", null, null).get("scene"))
                .isEqualTo("agent");
        assertThat(service().preview("act", null, "x", null, null).get("scene"))
                .isEqualTo("page_generate_from_plan");
    }
}

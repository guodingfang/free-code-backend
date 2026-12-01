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
        return new ItemServiceImpl(repository, miner, selector, aiJson, properties);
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
        assertThat(item.getType()).isEqualTo(AiQualityItem.TYPE_RULE);
        // 规则默认只进 act：进 plan 会改变规划，进 reason 会挤占决策预算
        assertThat(item.getLayers()).containsExactly(AiQualityItem.LAYER_ACT);
        assertThat(item.getDecidedBy()).isEqualTo("admin");
        verify(selector).invalidate();
    }

    @Test
    void manualVariantDefaultsToPlanAndAct() {
        AiQualityItem item = service().create(
                body("type", "VARIANT", "text", "页面只保留一个图表网格，多个图表用 Tabs 承载。"), "admin");
        assertThat(item.getType()).isEqualTo(AiQualityItem.TYPE_VARIANT);
        assertThat(item.getLayers())
                .containsExactly(AiQualityItem.LAYER_PLAN, AiQualityItem.LAYER_ACT);
        assertThat(item.getAppliesTo()).contains("page_plan");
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

    /** 规则是单句、变体可长：上限不同，混用会让"120 字"失去意义 */
    @Test
    void ruleTextHasTighterLimitThanVariant() {
        String longText = "这是一条很长的规则".repeat(20) + "。";
        assertThatThrownBy(() -> service().create(body("text", longText), "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("VARIANT");

        // 同样的正文声明成 VARIANT 就允许
        AiQualityItem item = service().create(body("type", "VARIANT", "text", longText), "admin");
        assertThat(item.getType()).isEqualTo(AiQualityItem.TYPE_VARIANT);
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

    /** 已停用的不能直接启用：要留"为什么退役"，复活请新建一条 */
    @Test
    void retiredCannotBeReactivated() {
        seed("r1", AiQualityItem.STATUS_RETIRED, AiQualityItem.SOURCE_AUTO_METRIC,
                "ChartPro 的 grids 必须是 array。", List.of(AiQualityItem.LAYER_ACT));
        assertThatThrownBy(() -> service().decide("r1", "activate", null, null, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不能直接启用");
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

    /** 批量**不整体回滚**：逐条结果，单条失败不影响其余 */
    @Test
    void batchDecideDoesNotRollbackWholeBatch() {
        seed("b1", AiQualityItem.STATUS_PENDING, AiQualityItem.SOURCE_AUTO_METRIC,
                "ChartPro 的 grids 必须是 array。", List.of(AiQualityItem.LAYER_ACT));
        seed("b2", AiQualityItem.STATUS_RETIRED, AiQualityItem.SOURCE_AUTO_METRIC,
                "TablePro 没有 showPagination 这个属性。", List.of(AiQualityItem.LAYER_ACT));

        Map<String, Object> result = service().decideBatch(List.of("b1", "b2", "b3"), "activate", "admin");

        assertThat(result.get("total")).isEqualTo(3);
        assertThat(result.get("succeeded")).isEqualTo(1);
        assertThat(result.get("failed")).isEqualTo(2);
        assertThat(store.get("b1").getStatus()).isEqualTo(AiQualityItem.STATUS_ACTIVE);
        // 失败的那条保持原状，没有被批量操作"顺手"改成别的
        assertThat(store.get("b2").getStatus()).isEqualTo(AiQualityItem.STATUS_RETIRED);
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

    @Test
    void previewDoesNotWriteOrCount() {
        when(selector.select(anyString(), anyString(), any(), any(), anyInt()))
                .thenReturn(List.of());
        Map<String, Object> result = service().preview("act", "page_generate", "做一个页面", null);

        assertThat(result.get("count")).isEqualTo(0);
        assertThat(result.get("layer")).isEqualTo("act");
        assertThat(result.get("conflicts")).isEqualTo(List.of());
        // 预览是"看一下"：如果它自己也扣预算/计数，效果回写的分母会被人为放大
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.never())
                .save(any(AiQualityItem.class));
    }

    /** 不给 scene 时按层推导：页面层默认 page_generate_from_plan（Agent 主路径） */
    @Test
    void previewDerivesDefaultSceneFromLayer() {
        when(selector.select(anyString(), anyString(), any(), any(), anyInt()))
                .thenReturn(List.of());
        assertThat(service().preview("plant".replace("plant", "plan"), null, "x", null).get("scene"))
                .isEqualTo("page_plan");
        assertThat(service().preview("reason", null, "x", null).get("scene"))
                .isEqualTo("agent");
        assertThat(service().preview("act", null, "x", null).get("scene"))
                .isEqualTo("page_generate_from_plan");
    }
}

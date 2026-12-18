package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiQualityItemRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 项挖掘：把反复出现的错误变成一句可注入的约束。
 * <p>
 * 三条硬约束各有对应测试：
 * <ol>
 *   <li>正文来自模板 + 契约真相，查不到契约就不生成（不猜）；</li>
 *   <li>只有契约类的机械项会自动启用，需求类一律 pending；</li>
 *   <li>幂等：重复挖到只刷新证据，绝不重置人工裁决。</li>
 * </ol>
 */
class ItemMinerTest {

    private final AiQualityItemRepository itemRepository = mock(AiQualityItemRepository.class);
    private final AiGenMetricRepository metricRepository = mock(AiGenMetricRepository.class);
    private final com.free.ai.client.knowledge.ComponentContractProvider contractProvider =
            mock(com.free.ai.client.knowledge.ComponentContractProvider.class);
    private final com.free.ai.client.eval.EvalRemoteClient evalRemoteClient =
            mock(com.free.ai.client.eval.EvalRemoteClient.class);
    private final com.free.ai.repository.AiGenSampleRepository sampleRepository =
            mock(com.free.ai.repository.AiGenSampleRepository.class);
    private final com.free.ai.repository.AiQualityCandidateRepository candidateRepository =
            mock(com.free.ai.repository.AiQualityCandidateRepository.class);
    private final AiProperties properties = new AiProperties();

    private final Map<String, AiQualityItem> store = new HashMap<>();

    private ItemMinerServiceImpl miner() {
        when(itemRepository.findByDedupKey(any()))
                .thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        when(itemRepository.findAllByOrderByCreatedAtDesc())
                .thenAnswer(inv -> new ArrayList<>(store.values()));
        doAnswer(inv -> {
            AiQualityItem item = inv.getArgument(0);
            store.put(item.getDedupKey(), item);
            return item;
        }).when(itemRepository).save(any(AiQualityItem.class));
        when(contractProvider.get(any()))
                .thenReturn(contract("{\"grids\":\"array\",\"title\":\"string\"}"));
        when(sampleRepository.findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenReturn(List.of());
        return new ItemMinerServiceImpl(itemRepository, metricRepository, contractProvider,
                evalRemoteClient, sampleRepository, candidateRepository, properties);
    }

    /** 构造一份"契约可读"的返回：props schema 给定了才能推出期望类型 */
    private com.free.ai.client.knowledge.ComponentContractProvider.ComponentContract contract(
            String propsJson) {
        try {
            return new com.free.ai.client.knowledge.ComponentContractProvider.ComponentContract(
                    new com.fasterxml.jackson.databind.ObjectMapper().readTree(propsJson),
                    null, null, "contract", true);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void metrics(String... signatures) {
        List<AiGenMetric> rows = new ArrayList<>();
        for (String signature : signatures) {
            AiGenMetric row = new AiGenMetric();
            row.setSource(AiGenMetric.SOURCE_EVAL);
            row.setOutcome(AiGenMetric.OUTCOME_SUCCESS);
            row.setScene("page_generate");
            row.setCreatedAt(LocalDateTime.now().minusHours(1));
            row.setIssueSignatures(List.of(signature));
            rows.add(row);
        }
        when(metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(any()))
                .thenReturn(rows);
    }

    // ---------------------------------------------------------------- 正文与分类

    @Test
    void unknownPropTextTalksAboutPlatformNotAboutModelMistake() {
        assertThat(ItemMinerServiceImpl.evalHint("hasDataSource")).contains("数据来源");
        // 断言名对模型没有意义：认不出的名字也要给一句能执行的话
        assertThat(ItemMinerServiceImpl.evalHint("someUnknownCheck")).doesNotContain("someUnknownCheck");
    }

    @Test
    void evalHintCoversCommonAssertions() {
        assertThat(ItemMinerServiceImpl.evalHint("type:TablePro")).contains("TablePro");
        assertThat(ItemMinerServiceImpl.evalHint("forbidden:Button")).contains("不要出现");
        assertThat(ItemMinerServiceImpl.evalHint("anyType:ChartPro|LineChart")).contains("之一");
        assertThat(ItemMinerServiceImpl.evalHint("child:PageContainer>TablePro")).contains("父级");
        assertThat(ItemMinerServiceImpl.evalHint("maxChartGrids")).contains("一个图表网格");
        assertThat(ItemMinerServiceImpl.evalHint("forbidInventedApis")).contains("不要编造");
    }

    /**
     * 评测硬检查码（sse / parseOk / schema / validated / errors …）不能全落进同一句兜底文案：
     * 那样不同检查码在台账里看起来就是"重复"的。
     */
    @Test
    void evalHintCoversRuntimeChecksWithDistinctText() {
        List<String> codes = List.of(
                "sse", "parseOk", "truncated", "schema", "validated", "errors", "applySmoke");
        Set<String> hints = new HashSet<>();
        for (String code : codes) {
            String hint = ItemMinerServiceImpl.evalHint(code);
            assertThat(hint).as(code)
                    .isNotEqualTo(ItemMinerServiceImpl.evalHint("someUnknownCheck"));
            hints.add(hint);
        }
        assertThat(hints).hasSize(codes.size());
    }

    /**
     * 目标码只能映射到**真实存在**的线上码。
     * <p>
     * 造一个不存在的码会让效果回写永远算不出命中，看起来像"这条无效"，
     * 而真相是"它根本没被度量"。
     */
    @Test
    void targetCodesOnlyMapToRealValidatorCodes() {
        assertThat(ItemMinerServiceImpl.targetCodesOf("hasDataSource"))
                .containsExactly("NO_DATA_BINDING");
        assertThat(ItemMinerServiceImpl.targetCodesOf("child:a>b"))
                .containsExactly("CHILD_TYPE");
        assertThat(ItemMinerServiceImpl.targetCodesOf("dict:tradeType"))
                .containsExactly("UNKNOWN_DICT");
        // 需求类断言线上没有对应码：必须留空 → 效果回写给 unmeasurable
        assertThat(ItemMinerServiceImpl.targetCodesOf("type:TablePro")).isEmpty();
        assertThat(ItemMinerServiceImpl.targetCodesOf("forbidInventedApis")).isEmpty();
    }

    @Test
    void layersMatchTheKindOfConstraint() {
        // 绑数据来源要在 plan 就生效（组件组合在那一步定死）
        assertThat(ItemMinerServiceImpl.layersForEval("hasDataSource"))
                .containsExactly(AiQualityItem.LAYER_PLAN, AiQualityItem.LAYER_ACT);
        // 需求类也要进 plan
        assertThat(ItemMinerServiceImpl.layersForEval("type:TablePro"))
                .containsExactly(AiQualityItem.LAYER_PLAN, AiQualityItem.LAYER_ACT);
        // 契约属性类不进 plan：规划阶段不写 props，注入了纯属浪费预算
        assertThat(ItemMinerServiceImpl.layersForEval("dict:tradeType"))
                .containsExactly(AiQualityItem.LAYER_ACT);
    }

    @Test
    void kindOfCheckSeparatesBindingFromStructure() {
        assertThat(ItemMinerServiceImpl.kindOfCheck("hasDataSource"))
                .isEqualTo(AiQualityItem.KIND_DATA_BINDING);
        assertThat(ItemMinerServiceImpl.kindOfCheck("child:a>b"))
                .isEqualTo(AiQualityItem.KIND_CHILD_TYPE);
        assertThat(ItemMinerServiceImpl.kindOfCheck("type:TablePro"))
                .isEqualTo(AiQualityItem.KIND_REQUIREMENT);
    }

    @Test
    void shortPropPathStripsCommonPrefixes() {
        assertThat(ItemMinerServiceImpl.shortPropPath("config.props.grids")).isEqualTo("grids");
        assertThat(ItemMinerServiceImpl.shortPropPath("props.title")).isEqualTo("title");
        assertThat(ItemMinerServiceImpl.shortPropPath("config.props.formItem.name"))
                .isEqualTo("formItem.name");
        assertThat(ItemMinerServiceImpl.shortPropPath("-")).isEqualTo("props");
    }

    // ---------------------------------------------------------------- 挖掘

    /** 契约查得到 → 生成一条正文指向契约真相的项 */
    @Test
    void createsItemFromContractTruth() {
        metrics("PROP_TYPE|ChartPro|config.props.grids");
        miner().mine(7);

        AiQualityItem item = store.get("item:metric:PROP_TYPE|ChartPro|config.props.grids");
        assertThat(item).isNotNull();
        assertThat(item.getType()).isEqualTo(AiQualityItem.TYPE_RULE);
        assertThat(item.getSource()).isEqualTo(AiQualityItem.SOURCE_AUTO_METRIC);
        // 正文说的是"平台要求什么"，不是"模型上次写错什么"
        assertThat(item.getText()).contains("ChartPro").contains("grids").contains("array");
        assertThat(item.getTargetCodes()).containsExactly("PROP_TYPE");
        assertThat(item.getComponent()).isEqualTo("ChartPro");
        assertThat(item.getLayers()).containsExactly(AiQualityItem.LAYER_ACT);
    }

    /** 契约查不到 → 不生成：一条错的项会跟随每一次生成，而看板看不出来 */
    @Test
    void skipsWhenContractUnavailable() {
        // 注意顺序：miner() 内部会 stub 一份"契约可读"，必须之后覆盖
        ItemMinerServiceImpl miner = miner();
        when(contractProvider.get(any())).thenReturn(
                com.free.ai.client.knowledge.ComponentContractProvider.ComponentContract.missing());
        metrics("PROP_TYPE|Mystery|config.props.grids");

        Map<String, Object> result = miner.mine(7);

        assertThat(store).isEmpty();
        assertThat(result.get("skipped")).isEqualTo(1);
    }

    /** 证据不够（条数/天数）就停在 pending：不能验证的东西自动上线等于把生产交给运气 */
    @Test
    void staysPendingWhenEvidenceIsThin() {
        metrics("PROP_TYPE|ChartPro|config.props.grids");
        miner().mine(7);
        AiQualityItem item = store.get("item:metric:PROP_TYPE|ChartPro|config.props.grids");
        assertThat(item.getStatus()).isEqualTo(AiQualityItem.STATUS_PENDING);
    }

    /**
     * 幂等：重复挖到只刷新证据，**绝不重置人工裁决**。
     * <p>
     * 否则人刚把一条退役掉，第二天又"变回 pending"——那等于人的决定有保质期。
     */
    @Test
    void repeatMiningDoesNotResetHumanDecision() {
        metrics("PROP_TYPE|ChartPro|config.props.grids");
        ItemMinerServiceImpl miner = miner();
        miner.mine(7);

        AiQualityItem item = store.get("item:metric:PROP_TYPE|ChartPro|config.props.grids");
        item.setStatus(AiQualityItem.STATUS_RETIRED);
        item.setDecidedBy("admin");
        item.setRetiredReason("误报");
        item.setText("人工改过的正文内容。");

        miner.mine(7);

        AiQualityItem after = store.get("item:metric:PROP_TYPE|ChartPro|config.props.grids");
        assertThat(after.getStatus()).isEqualTo(AiQualityItem.STATUS_RETIRED);
        assertThat(after.getDecidedBy()).isEqualTo("admin");
        assertThat(after.getRetiredReason()).isEqualTo("误报");
        // 人改过的正文不被覆盖
        assertThat(after.getText()).isEqualTo("人工改过的正文内容。");
    }

    /** 人没碰过的项，正文随模板升级刷新（契约补了期望类型就该同步过去） */
    @Test
    void templateUpgradeRefreshesUntouchedText() {
        metrics("PROP_TYPE|ChartPro|config.props.grids");
        ItemMinerServiceImpl miner = miner();
        miner.mine(7);
        AiQualityItem item = store.get("item:metric:PROP_TYPE|ChartPro|config.props.grids");
        item.setText("旧的模板正文");

        miner.mine(7);

        assertThat(store.get("item:metric:PROP_TYPE|ChartPro|config.props.grids").getText())
                .contains("ChartPro");
    }

    /**
     * 评测类项正文也是模板派生的：模板补了检查码之后，
     * 哪怕这一轮该检查码没再失败，存量 pending 项的正文也要刷新，
     * 否则旧项会一直挂着同一句兜底文案。
     */
    @Test
    void templateUpgradeRefreshesExistingEvalItemTextWithoutNewEvidence() {
        AiQualityItem existing = new AiQualityItem();
        existing.setId("old-eval");
        existing.setDedupKey("item:eval:parseOk");
        existing.setSource(AiQualityItem.SOURCE_AUTO_EVAL);
        existing.setStatus(AiQualityItem.STATUS_PENDING);
        String oldText = ItemMinerServiceImpl.evalHint("someUnknownCheck");
        existing.setText(oldText);
        existing.setTitle(oldText);
        store.put(existing.getDedupKey(), existing);

        miner().mine(7);

        AiQualityItem after = store.get("item:eval:parseOk");
        assertThat(after.getText()).contains("JSON");
        assertThat(after.getText()).isNotEqualTo(oldText);
        assertThat(after.getStatus()).isEqualTo(AiQualityItem.STATUS_PENDING);
    }

    /** 人工改过的评测项正文不随模板刷新（与 persist 同一口径） */
    @Test
    void templateUpgradeKeepsHumanEditedEvalText() {
        AiQualityItem existing = new AiQualityItem();
        existing.setId("human-eval");
        existing.setDedupKey("item:eval:parseOk");
        existing.setSource(AiQualityItem.SOURCE_AUTO_EVAL);
        existing.setStatus(AiQualityItem.STATUS_PENDING);
        existing.setText("人工改过的正文");
        existing.setTitle("人工改过的正文");
        existing.setDecidedBy("admin");
        store.put(existing.getDedupKey(), existing);

        miner().mine(7);

        assertThat(store.get("item:eval:parseOk").getText()).isEqualTo("人工改过的正文");
    }

    /** 评测类项一律 pending：需求约束的正确写法往往需要人来定 */
    @Test
    void evalFailuresBecomePendingItems() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper =
                new com.fasterxml.jackson.databind.ObjectMapper();
        when(evalRemoteClient.regressionLatest()).thenReturn(mapper.readTree(
                "{\"data\":{\"latest\":{\"runId\":\"run-1\"}}}"));
        when(evalRemoteClient.runCases("run-1")).thenReturn(mapper.readTree(
                "[{\"id\":\"P2-G03\",\"failedHardChecks\":[\"hasDataSource\"]}]"));

        miner().mine(7);

        AiQualityItem item = store.get("item:eval:hasDataSource");
        assertThat(item).isNotNull();
        assertThat(item.getSource()).isEqualTo(AiQualityItem.SOURCE_AUTO_EVAL);
        assertThat(item.getStatus()).isEqualTo(AiQualityItem.STATUS_PENDING);
        // 正文不能写成"哪条题没通过"：模型不知道 P2-G03 是什么
        assertThat(item.getText()).doesNotContain("P2-G03");
        // 用例 id 留在证据里，那是给人看的
        assertThat(String.valueOf(item.getEvidence())).contains("P2-G03");
    }

    /** 不同签名互不干扰：一条契约查不到不影响另一条生成 */
    @Test
    void oneUnresolvableSignatureDoesNotBlockOthers() {
        ItemMinerServiceImpl miner = miner();
        when(contractProvider.get("Mystery")).thenReturn(
                com.free.ai.client.knowledge.ComponentContractProvider.ComponentContract.missing());
        metrics("PROP_TYPE|ChartPro|config.props.grids", "PROP_TYPE|Mystery|config.props.x");
        miner.mine(7);

        assertThat(store.keySet())
                .contains("item:metric:PROP_TYPE|ChartPro|config.props.grids")
                .doesNotContain("item:metric:PROP_TYPE|Mystery|config.props.x");
    }

    // ---------------------------------------------------------------- 来源三：人改了什么

    /** 造一条协作样本：diff 里人删了 typesRemoved 里的组件 */
    private void sample(String id, String scene, List<String> typesRemoved,
                        List<String> typesAdded, String source) {
        com.free.ai.model.document.AiGenSample row = new com.free.ai.model.document.AiGenSample();
        row.setId(id);
        row.setScene(scene);
        row.setSource(source);
        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("typesRemoved", typesRemoved);
        diff.put("typesAdded", typesAdded);
        diff.put("magnitude", typesRemoved.size() + typesAdded.size());
        diff.put("summary", "人改了一些组件");
        row.setDiffJson(writeMap(diff));
        sampleRows.add(row);
    }

    private static String writeMap(Map<String, Object> map) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(map);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private final List<com.free.ai.model.document.AiGenSample> sampleRows = new ArrayList<>();

    /**
     * ★ 人删掉同一类组件 3 次以上 → 挖出一条「不要用它」的规则。
     * <p>
     * 这是 auto-sample 与 auto-metric 的本质分工：
     * 后者挖「校验器报出来的错」，前者挖「校验器不报、但人会手动删掉的东西」。
     */
    @Test
    void removedTypesBecomeSampleRule() {
        sample("S1", "page_generate", List.of("Button"), List.of(), "user");
        sample("S2", "page_generate", List.of("Button"), List.of(), "user");
        sample("S3", "page_generate", List.of("Button"), List.of(), "user");
        // 注意顺序：miner() 内部会重置 sampleRepository 的桩，必须之后再覆盖
        ItemMinerServiceImpl miner = miner();
        when(sampleRepository.findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenReturn(sampleRows);

        miner.mine(7);

        AiQualityItem item = store.get("item:sample:removed:Button");
        assertThat(item).isNotNull();
        assertThat(item.getSource()).isEqualTo(AiQualityItem.SOURCE_AUTO_SAMPLE);
        assertThat(item.getStatus()).isEqualTo(AiQualityItem.STATUS_PENDING);
        // 正文写"平台要求"，不写"人删了 X" —— 后者模型读不懂
        assertThat(item.getText()).contains("不要出现 Button").doesNotContain("人删掉了");
        // 证据里保留"人做了什么"的原话，那是给人看的
        assertThat(String.valueOf(item.getEvidence())).contains("人删掉了 Button");
    }

    /** 只 2 次不够：一两次改动可能只是那个人这次的想法 */
    @Test
    void belowThresholdDoesNotCreateSampleRule() {
        sample("S1", "page_generate", List.of("Button"), List.of(), "user");
        sample("S2", "page_generate", List.of("Button"), List.of(), "user");
        ItemMinerServiceImpl miner = miner();
        when(sampleRepository.findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenReturn(sampleRows);

        miner.mine(7);
        assertThat(store).isEmpty();
    }

    /** 评测样本不进：它跑的是固定题库，产生的 diff 只反映那几条题 */
    @Test
    void ignoresEvalSamples() {
        sample("S1", "page_generate", List.of("Button"), List.of(), "eval");
        sample("S2", "page_generate", List.of("Button"), List.of(), "eval");
        sample("S3", "page_generate", List.of("Button"), List.of(), "eval");
        ItemMinerServiceImpl miner = miner();
        when(sampleRepository.findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenReturn(sampleRows);

        miner.mine(7);
        assertThat(store).isEmpty();
    }

    /** 人补上的组件同样能成规则（"需要包含 X"） */
    @Test
    void addedTypesBecomeSampleRule() {
        sample("S1", "page_modify", List.of(), List.of("Pagination"), "user");
        sample("S2", "page_modify", List.of(), List.of("Pagination"), "user");
        sample("S3", "page_modify", List.of(), List.of("Pagination"), "user");
        ItemMinerServiceImpl miner = miner();
        when(sampleRepository.findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenReturn(sampleRows);

        miner.mine(7);

        AiQualityItem item = store.get("item:sample:added:Pagination");
        assertThat(item).isNotNull();
        assertThat(item.getText()).contains("需要包含 Pagination");
        assertThat(item.getStatus()).isEqualTo(AiQualityItem.STATUS_PENDING);
    }
}

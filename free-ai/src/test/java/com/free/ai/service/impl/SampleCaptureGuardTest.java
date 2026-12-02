package com.free.ai.service.impl;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 采集的两个防护：清洗注入文本、判断配对是否可信。
 * <p>
 * 两条都是实测踩出来的，不是预防性设计：
 * <ul>
 *   <li><b>463 条 user 消息里 384 条</b>尾部带着「[额外要求] …」这类注入文本；</li>
 *   <li>一条初稿只有 3 个元素、最终版 24 个元素，diff 报出 41 处改动 ——
 *       全部是垃圾，因为那根本不是同一页面的前后版本。</li>
 * </ul>
 */
class SampleCaptureGuardTest {

    // ------------------------------------------------------------------ 清洗注入

    /**
     * ★ 必须切掉注入块。
     * <p>
     * 不清洗会连锁三个问题：promptHash 去重失效、候选题面变成叠合物、
     * 注入文本本身被当成"需求"反向绑死断言。
     */
    @Test
    void stripsExtraRequirementBlock() {
        String dirty = "做一个持仓明细页，按交易单元查询。\n\n[额外要求]\n- 页面只保留一个图表网格";
        assertThat(SampleCaptureServiceImpl.cleanPrompt(dirty))
                .isEqualTo("做一个持仓明细页，按交易单元查询。");
    }

    @Test
    void stripsKnownDefectBlock() {
        String dirty = "做一个表格页\n\n[本平台已知缺陷（必须避免…）]\n- ChartPro 没有 legendPosition";
        assertThat(SampleCaptureServiceImpl.cleanPrompt(dirty)).isEqualTo("做一个表格页");
    }

    @Test
    void stripsExemplarBlock() {
        String dirty = "做一个指标卡页\n\n[同类页面的参考结构]\n- 18 个元素：PageContainer";
        assertThat(SampleCaptureServiceImpl.cleanPrompt(dirty)).isEqualTo("做一个指标卡页");
    }

    /** 干净的原话不能被改动 */
    @Test
    void keepsCleanPromptAsIs() {
        String clean = "做一个持仓明细页，按交易单元和日期查询，列表展示明细。";
        assertThat(SampleCaptureServiceImpl.cleanPrompt(clean)).isEqualTo(clean);
    }

    /** 清洗后为空时给 null，而不是空串 —— 空串会被当成"有 prompt"继续往下走 */
    @Test
    void emptyAfterCleanBecomesNull() {
        assertThat(SampleCaptureServiceImpl.cleanPrompt("[额外要求]\n- 只有注入")).isNull();
        assertThat(SampleCaptureServiceImpl.cleanPrompt("   ")).isNull();
        assertThat(SampleCaptureServiceImpl.cleanPrompt(null)).isNull();
    }

    /**
     * 只切已知段头，不做通用替换。
     * <p>
     * 不认识的格式宁可留着让人看见 —— 静默删掉未知内容会让"题面为什么少了一段"
     * 变成永远查不出来的悬案。
     */
    @Test
    void doesNotStripUnknownBlocks() {
        String unknown = "做一个页面\n\n[某个未知标记]\n- 内容";
        assertThat(SampleCaptureServiceImpl.cleanPrompt(unknown)).contains("[某个未知标记]");
    }

    // ------------------------------------------------------------------ 配对可信度

    /**
     * ★ 最终版比初稿大太多 → 不是同一页面的前后版本。
     * <p>
     * 实测踩到：初稿 3 个元素、最终版 24 个，diff 报 41 处改动，全是垃圾。
     */
    @Test
    void rejectsWhenFinalIsMuchBiggerThanDraft() {
        String reason = SampleCaptureServiceImpl.checkPairing(
                null, "2103034169192497154", "page_generate", 3, 24);
        assertThat(reason).contains("相差过多").contains("24").contains("3");
    }

    /** page_modify 必须指向同一个页面：初稿带回的 pageId 与上报的不一致就是配错了 */
    @Test
    void rejectsWhenModifyTargetMismatches() {
        String reason = SampleCaptureServiceImpl.checkPairing(
                "2103034169192497154", "2126167246689185794", "page_modify", 10, 12);
        assertThat(reason).contains("不是同一页面");
    }

    /** 正常编辑：尺寸相近、同页面 → 可信 */
    @Test
    void acceptsPlausiblePairing() {
        assertThat(SampleCaptureServiceImpl.checkPairing(
                null, "2103034169192497154", "page_generate", 10, 12)).isNull();
        assertThat(SampleCaptureServiceImpl.checkPairing(
                "2103034169192497154", "2103034169192497154", "page_modify", 10, 9)).isNull();
    }

    /**
     * 新页面（page_generate）时 AI 会自己给 schema 起名，与真实 pageId 天然不同 ——
     * 这种不一致**不能**判成配错，否则所有整页生成都会被拒。
     */
    @Test
    void allowsDifferentPageIdOnGenerate() {
        assertThat(SampleCaptureServiceImpl.checkPairing(
                "page_revenue_overview", "2103034169192497154", "page_generate", 8, 9)).isNull();
    }

    /** 初稿解析不出元素数时没有可比对象，不该拦（宁可少判，不要误杀） */
    @Test
    void allowsWhenDraftUnknown() {
        assertThat(SampleCaptureServiceImpl.checkPairing(
                null, "2103034169192497154", "page_generate", 0, 24)).isNull();
    }

    /**
     * 阈值边界：倍数超了但绝对差很小（10 → 31）时不拦 ——
     * 那是"人补了 21 个元素"，正常编辑；
     * 而小基数放大（3 → 24）必须拦。
     */
    @Test
    void thresholdRequiresBothRatioAndAbsoluteGap() {
        // 10 → 31：3.1 倍，但绝对差 21 > 8 且 final > 3*ai → 拦
        assertThat(SampleCaptureServiceImpl.checkPairing(
                null, "p", "page_generate", 10, 31)).isNotNull();
        // 4 → 12：正好 3 倍，不满足 > 3*ai，放行
        assertThat(SampleCaptureServiceImpl.checkPairing(
                null, "p", "page_generate", 4, 12)).isNull();
        // 6 → 20：3.3 倍但差 14 > 8 → 拦
        assertThat(SampleCaptureServiceImpl.checkPairing(
                null, "p", "page_generate", 6, 20)).isNotNull();
        // 20 → 21：正常
        assertThat(SampleCaptureServiceImpl.checkPairing(
                null, "p", "page_generate", 20, 21)).isNull();
    }
}

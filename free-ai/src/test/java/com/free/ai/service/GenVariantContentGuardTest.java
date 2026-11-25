package com.free.ai.service;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenVariant;
import com.free.ai.repository.AiEvalRunTaskRepository;
import com.free.ai.repository.AiGenVariantRepository;
import com.free.ai.service.impl.GenVariantServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 变体正文的「可读性」校验。
 * <p>
 * 背景（真实踩到）：用 PowerShell 调 `propose` 时中文被编码丢失，写进了 33 个 `?`。
 * 因为问号不影响校验错误数，它**通过了 A/B 并被自动采纳**，于是这条垃圾变体开始
 * 注入每一次生成的 prompt，而页面上只显示一串问号 —— 没有人能从指标上看出来。
 * <p>
 * 所以校验必须落在两个地方：**创建时**和**采纳时**。
 * 后者尤其重要：库里可能已经有历史垃圾数据，而采纳才是真正影响生产的动作。
 */
class GenVariantContentGuardTest {

    private final AiGenVariantRepository repository = mock(AiGenVariantRepository.class);
    private final AiEvalRunTaskRepository runTaskRepository = mock(AiEvalRunTaskRepository.class);
    private final AiProperties properties = new AiProperties();
    private final GenVariantServiceImpl service =
            new GenVariantServiceImpl(repository, properties, runTaskRepository);

    private void saveEchoes() {
        when(repository.save(any(AiGenVariant.class))).thenAnswer(inv -> inv.getArgument(0));
        when(repository.count()).thenReturn(0L);
    }

    // ------------------------------------------------------------------ 创建时

    @Test
    void rejectsContentWithOnlyQuestionMarks() {
        assertThatThrownBy(() -> service.propose("PROMPT_FRAGMENT", "??????????????????", "test"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("可读字符");
    }

    @Test
    void rejectsContentWithOnlySymbols() {
        assertThatThrownBy(() -> service.propose("PROMPT_FRAGMENT", "*** ... --- !!!", "test"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("可读字符");
    }

    @Test
    void rejectsBlankContent() {
        assertThatThrownBy(() -> service.propose("PROMPT_FRAGMENT", "   ", "test"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsChineseContent() {
        saveEchoes();
        AiGenVariant created = service.propose("PROMPT_FRAGMENT",
                "数据卡片必须绑定真实数据来源", "test");
        assertThat(created.getContent()).isEqualTo("数据卡片必须绑定真实数据来源");
        assertThat(created.getStatus()).isEqualTo(GenVariantServiceImpl.STATUS_DRAFT);
    }

    /** 中英混排、带标点、带数字都应放行 */
    @Test
    void acceptsMixedContent() {
        saveEchoes();
        AiGenVariant created = service.propose("PROMPT_FRAGMENT",
                "图表 series 用 bar+line（2 条），禁止 column。", "test");
        assertThat(created.getContent()).contains("bar+line");
    }

    // ------------------------------------------------------------------ 采纳时

    /**
     * 库里已有垃圾内容时，采纳必须被拒 —— 这是最后一道闸门，
     * 因为采纳才是真正把正文拼进每一次生成的动作。
     */
    @Test
    void rejectsAdoptingGarbageContent() {
        AiGenVariant garbage = new AiGenVariant();
        garbage.setId("v-bad");
        garbage.setContent("??????????????????");
        garbage.setStatus(GenVariantServiceImpl.STATUS_TESTING);
        when(repository.findById("v-bad")).thenReturn(Optional.of(garbage));

        assertThatThrownBy(() -> service.decide("v-bad", "adopt", "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("可读字符");
    }

    /** 非采纳动作不受影响：淘汰/下架/测试中 都不注入，没理由拦 */
    @Test
    void otherActionsStillWorkOnGarbageContent() {
        AiGenVariant garbage = new AiGenVariant();
        garbage.setId("v-bad2");
        garbage.setContent("??????");
        garbage.setStatus(GenVariantServiceImpl.STATUS_TESTING);
        when(repository.findById("v-bad2")).thenReturn(Optional.of(garbage));
        when(repository.save(any(AiGenVariant.class))).thenAnswer(inv -> inv.getArgument(0));

        AiGenVariant retired = service.decide("v-bad2", "retire", "admin");

        assertThat(retired.getStatus()).isEqualTo(GenVariantServiceImpl.STATUS_RETIRED);
    }

    @Test
    void adoptsReadableContent() {
        AiGenVariant good = new AiGenVariant();
        good.setId("v-good");
        good.setContent("页面只保留一个图表网格");
        good.setStatus(GenVariantServiceImpl.STATUS_TESTING);
        when(repository.findById("v-good")).thenReturn(Optional.of(good));
        when(repository.save(any(AiGenVariant.class))).thenAnswer(inv -> inv.getArgument(0));

        AiGenVariant adopted = service.decide("v-good", "adopt", "admin");

        assertThat(adopted.getStatus()).isEqualTo(GenVariantServiceImpl.STATUS_ADOPTED);
    }

    /**
     * 自动裁决同样要拦：指标达标但内容不可读 → 判 rejected 并说明原因。
     * <p>
     * 这正是实际发生的路径：垃圾变体因为"问号不影响校验错误数"通过了 A/B。
     */
    @Test
    void autoDecideRejectsUnreadableContentEvenWhenMetricsImprove() {
        AiGenVariant garbage = new AiGenVariant();
        garbage.setId("v-bad3");
        garbage.setContent("??????????????????");
        garbage.setStatus(GenVariantServiceImpl.STATUS_TESTING);
        when(repository.findById("v-bad3")).thenReturn(Optional.of(garbage));
        when(repository.save(any(AiGenVariant.class))).thenAnswer(inv -> inv.getArgument(0));

        var result = service.recordAbResult("v-bad3",
                java.util.Map.of("errorCount", 1, "warningCount", 2, "caseCount", 5),
                java.util.Map.of("errorCount", 0, "warningCount", 0, "caseCount", 5),
                true);

        assertThat(result.get("decision")).isEqualTo(GenVariantServiceImpl.STATUS_REJECTED);
        assertThat(String.valueOf(result.get("why"))).contains("可读字符");
    }

    @Test
    void isAbRunningReturnsFalseWithoutTasks() {
        when(runTaskRepository.findByStatusIn(any())).thenReturn(List.of());
        assertThat(service.isAbRunning("v-1")).isFalse();
    }

    @Test
    void isAbRunningIsBlankSafe() {
        assertThat(service.isAbRunning(null)).isFalse();
        assertThat(service.isAbRunning("  ")).isFalse();
    }
}

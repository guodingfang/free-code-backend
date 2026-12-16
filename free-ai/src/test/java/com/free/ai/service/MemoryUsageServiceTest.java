package com.free.ai.service;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.service.impl.MemoryUsageServiceImpl;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 记忆最近命中：哪些生成用到了哪些记忆。
 * <p>
 * <b>为什么值得测</b>：这个接口是「Agent 记忆」页面里唯一能回答
 * 「它到底有没有被用上」的数据。错一个 total、漏一个 missing，
 * 页面会给出「记忆没人用」或「命中 3 条只见 2 条」的错觉 —— 而这两种错觉
 * 恰好会让整个模块被判定为没用。
 */
class MemoryUsageServiceTest {

    private final AiGenMetricRepository metricRepository = mock(AiGenMetricRepository.class);
    private final AiQualityItemRepository itemRepository = mock(AiQualityItemRepository.class);

    private MemoryUsageServiceImpl service() {
        when(itemRepository.findAllById(any())).thenAnswer(inv -> {
            // Mockito 在重新打桩时会用 null 调一次 mock：这里要容错，
            // 否则第二次调用 service() 就 NPE（测试里的桩应该像真实仓储一样稳）
            Object rawArg = inv.getArgument(0);
            if (!(rawArg instanceof Iterable<?> ids)) {
                return List.of();
            }
            List<AiQualityItem> out = new ArrayList<>();
            for (Object raw : ids) {
                String id = String.valueOf(raw);
                if ("I-1".equals(id)) {
                    out.add(item("I-1", "ChartPro 没有 legendPosition", "UNKNOWN_PROP"));
                } else if ("I-2".equals(id)) {
                    out.add(item("I-2", "数据组件必须绑定数据源", "DATA_BINDING"));
                }
            }
            return out;
        });
        return new MemoryUsageServiceImpl(metricRepository, itemRepository);
    }

    private static AiQualityItem item(String id, String title, String kind) {
        AiQualityItem item = new AiQualityItem();
        item.setId(id);
        item.setTitle(title);
        item.setKind(kind);
        item.setStatus(AiQualityItem.STATUS_ACTIVE);
        return item;
    }

    private static AiGenMetric metric(String messageId, String source, List<String> lessons) {
        AiGenMetric row = new AiGenMetric();
        row.setMessageId(messageId);
        row.setTraceId("trace-" + messageId);
        row.setScene("page_generate");
        row.setSource(source);
        row.setLessonIds(lessons);
        row.setCreatedAt(LocalDateTime.now());
        return row;
    }

    /** ★ 只统计 lessonIds 非空的生成；total / hitTotal / bySource 各自正确 */
    @Test
    void countsOnlyGenerationsWithLessons() {
        when(metricRepository.findByCreatedAtAfterOrderByCreatedAtDesc(any())).thenReturn(List.of(
                metric("m1", "user", List.of("I-1")),
                metric("m2", "user", List.of()),
                metric("m3", "eval", List.of("I-1", "I-2")),
                metric("m4", null, List.of("I-missing"))));

        Map<String, Object> result = service().usages(30, 20);

        assertThat(result.get("total")).isEqualTo(3);
        assertThat(result.get("hitTotal")).isEqualTo(4);
        @SuppressWarnings("unchecked")
        Map<String, Object> bySource = (Map<String, Object>) result.get("bySource");
        assertThat(bySource).containsEntry("user", 1)
                .containsEntry("eval", 1).containsEntry("unknown", 1);
        assertThat((List<?>) result.get("usages")).hasSize(3);
    }

    /** ★ limit 只截 usages，不改 total —— 否则「最近 5 条」会被误读成「一共只有 5 次」 */
    @Test
    void limitCapsUsagesButNotTotals() {
        List<AiGenMetric> rows = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            rows.add(metric("m" + i, "user", List.of("I-1")));
        }
        when(metricRepository.findByCreatedAtAfterOrderByCreatedAtDesc(any())).thenReturn(rows);

        Map<String, Object> result = service().usages(30, 2);

        assertThat((List<?>) result.get("usages")).hasSize(2);
        assertThat(result.get("total")).isEqualTo(5);
        assertThat(result.get("hitTotal")).isEqualTo(5);
    }

    /** 保持仓储返回的顺序（按时间倒序），不自己重排 */
    @Test
    void keepsNewestFirst() {
        when(metricRepository.findByCreatedAtAfterOrderByCreatedAtDesc(any())).thenReturn(List.of(
                metric("newest", "user", List.of("I-1")),
                metric("older", "user", List.of("I-1"))));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> usages =
                (List<Map<String, Object>>) service().usages(30, 20).get("usages");

        assertThat(usages).extracting(u -> u.get("messageId"))
                .containsExactly("newest", "older");
    }

    /** 缺失的 item 不静默丢弃：保留 id + missing 标记 */
    @Test
    void missingItemIsKeptWithMarker() {
        when(metricRepository.findByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenReturn(List.of(metric("m1", "user", List.of("I-1", "I-missing"))));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> usages =
                (List<Map<String, Object>>) service().usages(30, 20).get("usages");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) usages.get(0).get("items");

        assertThat(items).hasSize(2);
        Map<String, Object> missing = items.get(1);
        assertThat(missing.get("id")).isEqualTo("I-missing");
        assertThat(missing.get("missing")).isEqualTo(true);
        assertThat(missing.get("title")).asString().contains("已删除");
    }

    /** 空窗口：0 / 0 / [] 且不报错 */
    @Test
    void emptyWindowIsZeroNotError() {
        when(metricRepository.findByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenReturn(List.of());

        Map<String, Object> result = service().usages(30, 20);

        assertThat(result.get("total")).isEqualTo(0);
        assertThat(result.get("hitTotal")).isEqualTo(0);
        assertThat((List<?>) result.get("usages")).isEmpty();
        assertThat(result).doesNotContainKey("unavailable");
    }

    /** 读埋点失败 → total=null + unavailable，不能假装"0 次命中" */
    @Test
    void repositoryFailureIsUnavailableNotZero() {
        when(metricRepository.findByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenThrow(new RuntimeException("mongo down"));

        Map<String, Object> result = service().usages(30, 20);

        assertThat(result.get("total")).isNull();
        assertThat(result.get("hitTotal")).isNull();
        assertThat(result.get("unavailable")).isEqualTo(true);
        assertThat((List<?>) result.get("usages")).isEmpty();
    }

    /** days / limit 的缺省与上限夹取 */
    @Test
    void clampsWindowAndLimit() {
        when(metricRepository.findByCreatedAtAfterOrderByCreatedAtDesc(any()))
                .thenReturn(List.of());

        Map<String, Object> defaults = service().usages(0, 0);
        assertThat(defaults.get("days")).isEqualTo(30);
        assertThat(defaults.get("limit")).isEqualTo(20);

        Map<String, Object> capped = service().usages(999, 999);
        assertThat(capped.get("days")).isEqualTo(180);
        assertThat(capped.get("limit")).isEqualTo(100);
    }

    /** resolve：去重保序 + 找到的给标题、找不到的标记 missing */
    @Test
    void resolvePreservesOrderAndMarksMissing() {
        List<Map<String, Object>> items = service().resolve(
                List.of("I-2", "I-missing", "I-1", "I-2"));

        assertThat(items).hasSize(3);
        assertThat(items).extracting(i -> i.get("id"))
                .containsExactly("I-2", "I-missing", "I-1");
        assertThat(items.get(0).get("title")).isEqualTo("数据组件必须绑定数据源");
        assertThat(items.get(0).get("kind")).isEqualTo("DATA_BINDING");
        assertThat(items.get(1).get("missing")).isEqualTo(true);
        assertThat(items.get(2).get("id")).isEqualTo("I-1");
    }

    /** 没有 title 时用正文兜底；正文也没有给「（无标题）」，不返回 null 标题 */
    @Test
    void titleFallsBackToTextThenPlaceholder() {
        AiQualityItem noTitle = new AiQualityItem();
        noTitle.setId("I-1");
        noTitle.setText("  这是一段很长很长很长的记忆正文，用来测试标题兜底逻辑是否生效  ");
        AiQualityItem empty = new AiQualityItem();
        empty.setId("I-2");
        // 先拿到 service（它会重置 findAllById 的桩），再覆盖本用例的返回值
        MemoryUsageServiceImpl svc = service();
        when(itemRepository.findAllById(any())).thenReturn(List.of(noTitle, empty));

        List<Map<String, Object>> items = svc.resolve(List.of("I-1", "I-2"));

        assertThat(String.valueOf(items.get(0).get("title"))).startsWith("这是一段很长很长很长的记忆正文");
        assertThat(items.get(1).get("title")).isEqualTo("（无标题）");
    }
}

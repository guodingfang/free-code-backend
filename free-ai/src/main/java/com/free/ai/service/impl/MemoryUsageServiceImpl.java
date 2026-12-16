package com.free.ai.service.impl;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.service.MemoryUsageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 记忆最近命中：只读 {@code ai_gen_metrics.lessonIds}，不新增采集。
 * <p>
 * 口径说明（前端/文档要照抄）：
 * <ul>
 *   <li><b>只统计实际记在 metric 上的注入</b>：一次生成如果没写 {@code lessonIds}
 *       （例如注入开关关闭、或埋点写入失败），这里就看不到它 —— 不是"没有命中"，
 *       是"没有记录"；</li>
 *   <li>包含评测流量（{@code source=eval}）。评测同样会注入记忆，也能验证记忆是否生效；
 *       每行带 {@code source}，前端可区分「用户 / 评测」；</li>
 *   <li>count 用 int：仓库的 JacksonConfig 会把 Long 序列化成字符串。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryUsageServiceImpl implements MemoryUsageService {

    private static final int DEFAULT_DAYS = 30;
    private static final int MAX_DAYS = 180;
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;
    private static final String MISSING_TITLE = "（已删除）";

    private final AiGenMetricRepository metricRepository;
    private final AiQualityItemRepository itemRepository;

    @Override
    public Map<String, Object> usages(int days, int limit) {
        int window = days <= 0 ? DEFAULT_DAYS : Math.min(days, MAX_DAYS);
        int cap = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", window);
        result.put("limit", cap);

        List<AiGenMetric> rows;
        try {
            rows = metricRepository.findByCreatedAtAfterOrderByCreatedAtDesc(
                    LocalDateTime.now().minusDays(window));
        } catch (RuntimeException e) {
            // 读不到不能假装"0 次命中"：total 给 null，前端显示「取不到」。
            // 给 0 会把一次读取故障说成"记忆没人用"，那正是这个页面最怕的误读。
            log.warn("读取生成埋点失败，记忆命中暂不可用: {}", e.getMessage());
            result.put("total", null);
            result.put("hitTotal", null);
            result.put("bySource", Map.of());
            result.put("usages", List.of());
            result.put("unavailable", true);
            return result;
        }

        List<AiGenMetric> withLessons = new ArrayList<>();
        for (AiGenMetric row : rows == null ? List.<AiGenMetric>of() : rows) {
            if (row != null && row.getLessonIds() != null && !row.getLessonIds().isEmpty()) {
                withLessons.add(row);
            }
        }

        Map<String, Integer> bySource = new LinkedHashMap<>();
        int hitTotal = 0;
        for (AiGenMetric row : withLessons) {
            String source = StringUtils.hasText(row.getSource()) ? row.getSource() : "unknown";
            bySource.merge(source, 1, Integer::sum);
            hitTotal += row.getLessonIds().size();
        }
        result.put("total", withLessons.size());
        result.put("hitTotal", hitTotal);
        result.put("bySource", bySource);

        List<Map<String, Object>> usages = new ArrayList<>();
        for (AiGenMetric row : withLessons) {
            if (usages.size() >= cap) {
                break;
            }
            Map<String, Object> usage = new LinkedHashMap<>();
            usage.put("messageId", row.getMessageId());
            usage.put("traceId", row.getTraceId());
            usage.put("scene", row.getScene());
            usage.put("source", row.getSource());
            // 交给全局 Jackson 格式化（与其它接口一致：yyyy-MM-dd HH:mm:ss）
            usage.put("createdAt", row.getCreatedAt());
            usage.put("items", resolve(row.getLessonIds()));
            usages.add(usage);
        }
        result.put("usages", usages);
        return result;
    }

    @Override
    public List<Map<String, Object>> resolve(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        for (String id : ids) {
            if (StringUtils.hasText(id)) {
                ordered.add(id);
            }
        }
        if (ordered.isEmpty()) {
            return List.of();
        }

        Map<String, AiQualityItem> found = new HashMap<>();
        try {
            for (AiQualityItem item : itemRepository.findAllById(ordered)) {
                if (item != null && item.getId() != null) {
                    found.put(item.getId(), item);
                }
            }
        } catch (RuntimeException e) {
            // 解析失败时仍返回 id 列表（missing 标记），不把整个命中去掉
            log.warn("解析记忆标题失败: {}", e.getMessage());
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : ordered) {
            AiQualityItem item = found.get(id);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            if (item == null) {
                // 保留而不是丢弃：否则"命中 3 条只看到 2 条"会让人以为统计错了
                row.put("title", MISSING_TITLE);
                row.put("missing", true);
            } else {
                row.put("title", titleOf(item));
                row.put("kind", item.getKind());
                row.put("status", item.getStatus());
            }
            out.add(row);
        }
        return out;
    }

    /** 展示用标题：没有 title 就取正文前 30 字，别让列表出现空标题 */
    private static String titleOf(AiQualityItem item) {
        if (StringUtils.hasText(item.getTitle())) {
            return item.getTitle();
        }
        String text = item.getText();
        if (!StringUtils.hasText(text)) {
            return "（无标题）";
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() <= 30 ? flat : flat.substring(0, 30) + "…";
    }
}

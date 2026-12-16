package com.free.ai.service.impl;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.service.MemoryUsageService;
import com.free.ai.service.SampleCaptureService;
import com.free.ai.service.QualityAdoptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 采用率采集实现。
 * <p>
 * 定位顺序：messageId（精确）→ conversationId 最近一条（兜底）。
 * 兜底是必要的：前端保存页面时可能只拿得到会话 id（比如从草稿恢复的）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QualityAdoptionServiceImpl implements QualityAdoptionService {

    private static final List<String> VALID_ACTIONS = List.of(
            AiGenMetric.ADOPTION_AS_IS,
            AiGenMetric.ADOPTION_EDITED,
            AiGenMetric.ADOPTION_DISCARDED);

    private final AiGenMetricRepository repository;
    /** 采集协作样本：旁路，失败不影响采纳上报 */
    private final SampleCaptureService sampleCaptureService;
    /**
     * 把本次生成实际注入的记忆 id 解析成标题，回给前端。
     * <p>
     * 「本次参考了 N 条记忆」是让记忆被看见的最直接方式：人保存页面时
     * 顺手就能看到这次生成用了哪些经验，而不是去另一个页面翻统计。
     * 旁路：解析失败最多返回空列表，绝不影响采纳上报本身。
     */
    private final MemoryUsageService memoryUsageService;

    @Override
    public Map<String, Object> report(Map<String, Object> body) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (body == null) {
            throw new IllegalArgumentException("body 不能为空");
        }
        String action = text(body.get("action"));
        if (!VALID_ACTIONS.contains(action)) {
            throw new IllegalArgumentException(
                    "action 只能是 " + String.join(" / ", VALID_ACTIONS) + "，收到: " + action);
        }
        // 三种定位方式，优先级从精确到模糊：
        //   traceId（Agent 的 runId）→ messageId（本服务消息）→ conversationId（会话最近一次）
        String traceId = text(body.get("traceId"));
        if (!StringUtils.hasText(traceId)) {
            // 兼容前端直接传 runId 的写法：Agent 侧就叫 runId，没必要让前端多记一个字段名
            traceId = text(body.get("runId"));
        }
        String messageId = text(body.get("messageId"));
        if (!StringUtils.hasText(messageId)) {
            // 输入容忍旧名：前后端部署不同步的窗口期、以及按旧文档写的脚本仍能命中。
            // 与上面 runId 别名同一模式。**输出侧只发 messageId**，不留双名。
            messageId = text(body.get("assistantMessageId"));
        }
        String conversationId = text(body.get("conversationId"));

        AiGenMetric metric = locate(traceId, messageId, conversationId);
        result.put("messageId", messageId);
        result.put("traceId", traceId);
        String pageId = text(body.get("pageId"));
        if (metric == null) {
            // 找不到不报错：埋点是旁路，不能因为"这次生成没落指标"就让用户的保存失败
            result.put("updated", false);
            result.put("reason", "not_found");
            log.debug("采用上报未匹配到观测点 traceId={}, messageId={}, conversationId={}",
                    traceId, messageId, conversationId);
            // 即使没命中也要把 action 原样回传：前端可能展示"已记录"，不需要知道匹配细节
            result.put("adoption", action);
            // **仍然采集**：样本来自 (messageId, pageId) 与页面服务，
            // 不依赖埋点那一行。埋点缺失（老数据、跨环境重放）不该连带丢掉样本 ——
            // 样本才是飞轮的原料，采纳标记只是它上面的一个属性。
            captureSample(messageId, pageId, action, traceId, result);
            // 没定位到埋点就没有 lessonIds 可查 —— 给空列表而不是省略字段，
            // 前端不用为"字段在不在"写分支
            result.put("memories", List.of());
            return result;
        }
        metric.setAdoption(action);
        if (AiGenMetric.ADOPTION_EDITED.equals(action)) {
            metric.setEditedRatio(number(body.get("editedRatio")));
        } else {
            // 非 edited 时清掉：用户先改后原样保存，留着旧比例会让"平均改动比例"失真
            metric.setEditedRatio(null);
        }
        // 人最终保存到哪个页面：用例飞轮的原料。
        // 只记不消费 —— 没有它，以后取不回"人认可过的那一版 schema"，样本永久丢失。
        if (StringUtils.hasText(pageId)) {
            metric.setPageId(pageId);
        }
        repository.save(metric);
        log.info("采用结果已回写 traceId={}, messageId={}, action={}, editedRatio={}, pageId={}",
                metric.getTraceId(), metric.getMessageId(), action, metric.getEditedRatio(),
                metric.getPageId());

        captureSample(messageId, pageId, action, traceId, result);

        result.put("updated", true);
        result.put("adoption", action);
        result.put("messageId", metric.getMessageId());
        result.put("memories", memoriesOf(metric));
        return result;
    }

    /** 本次生成用到的记忆（id -> 标题）；没有注入就返回空列表 */
    private List<Map<String, Object>> memoriesOf(AiGenMetric metric) {
        if (metric == null || metric.getLessonIds() == null || metric.getLessonIds().isEmpty()) {
            return List.of();
        }
        try {
            return memoryUsageService.resolve(metric.getLessonIds());
        } catch (RuntimeException e) {
            // 旁路：标题解析失败不影响采纳结果
            log.debug("解析本次记忆失败 messageId={}: {}", metric.getMessageId(), e.getMessage());
            return List.of();
        }
    }

    /**
     * 采集协作样本，并把结果写进响应。
     * <p>
     * <b>为什么单独抽出来</b>：它在两个分支里都要跑 ——
     * 命中埋点时跑，没命中埋点时**也要**跑。
     * 样本来自 {@code (messageId, pageId)} 与页面服务，不依赖埋点那一行；
     * 埋点缺失（老数据、跨环境重放、指标写入失败）不该连带丢掉样本，
     * 因为样本才是飞轮的原料，采纳标记只是它上面的一个属性。
     *
     * <p>
     * <b>为什么 {@code captured} 必须无条件回传</b>：包括没传 pageId 的情况。
     * 只给成功路径回传时，前端无法区分三种完全不同的状态 ——
     * 「采集成没成」「埋点/参数没接上」「这次确实没有改动」。
     * 而「候选一条都没有」恰恰是最需要判断原因的场景。
     */
    private void captureSample(String messageId, String pageId, String action, String traceId,
                               Map<String, Object> result) {
        if (!StringUtils.hasText(pageId)) {
            // 没传 pageId：最常见、也最容易被忽略的失败原因。
            // 明确回传，前端就能直接提示「保存时没带上 pageId」，
            // 而不是让人去猜为什么样本池一直是空的。
            result.put("captured", false);
            result.put("captureReason", "no_pageId");
            return;
        }
        Map<String, Object> captured = sampleCaptureService.capture(
                messageId, pageId, action, traceId);
        result.put("captured", captured.get("captured"));
        if (captured.get("sampleId") != null) {
            result.put("sampleId", captured.get("sampleId"));
        }
        if (captured.get("reason") != null) {
            result.put("captureReason", captured.get("reason"));
        }
    }

    /**
     * 按优先级定位观测点。
     * <p>
     * <b>传了就只认它，不再往下降级</b>：传了 messageId 却没命中时若退化成
     * conversationId，会把采用结果挂到**另一次**生成上——那比不记录更糟，
     * 因为数据看起来是对的。
     */
    private AiGenMetric locate(String traceId, String messageId, String conversationId) {
        try {
            if (StringUtils.hasText(traceId)) {
                List<AiGenMetric> rows = repository.findByTraceIdOrderByCreatedAtDesc(traceId);
                return rows == null || rows.isEmpty() ? null : rows.get(0);
            }
            if (StringUtils.hasText(messageId)) {
                return repository.findFirstByMessageId(messageId).orElse(null);
            }
            if (StringUtils.hasText(conversationId)) {
                List<AiGenMetric> rows =
                        repository.findByConversationIdOrderByCreatedAtDesc(conversationId);
                return rows == null || rows.isEmpty() ? null : rows.get(0);
            }
        } catch (RuntimeException e) {
            log.warn("采用上报查询失败: {}", e.getMessage());
        }
        return null;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private static Double number(Object value) {
        if (value instanceof Number n) {
            double raw = n.doubleValue();
            return raw < 0 ? 0d : Math.min(1d, raw);
        }
        if (value instanceof String s && StringUtils.hasText(s)) {
            try {
                double raw = Double.parseDouble(s.trim());
                return raw < 0 ? 0d : Math.min(1d, raw);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}

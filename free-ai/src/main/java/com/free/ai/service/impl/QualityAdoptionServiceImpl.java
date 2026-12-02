package com.free.ai.service.impl;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenMetricRepository;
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
        if (metric == null) {
            // 找不到不报错：埋点是旁路，不能因为"这次生成没落指标"就让用户的保存失败
            result.put("updated", false);
            result.put("reason", "not_found");
            log.debug("采用上报未匹配到观测点 traceId={}, messageId={}, conversationId={}",
                    traceId, messageId, conversationId);
            // 即使没命中也要把 action 原样回传：前端可能展示"已记录"，不需要知道匹配细节
            result.put("adoption", action);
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
        String pageId = text(body.get("pageId"));
        if (StringUtils.hasText(pageId)) {
            metric.setPageId(pageId);
        }
        repository.save(metric);
        log.info("采用结果已回写 traceId={}, messageId={}, action={}, editedRatio={}, pageId={}",
                metric.getTraceId(), metric.getMessageId(), action, metric.getEditedRatio(),
                metric.getPageId());

        // ---- 采集协作样本（AI 初稿 vs 人最终保存版）
        // 这是「不该有什么」的唯一来源：单样本只能推出"有什么"，一对样本才能推出"不该有什么"。
        // 旁路调用：采集失败绝不影响采纳上报本身。
        if (StringUtils.hasText(pageId)) {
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

        result.put("updated", true);
        result.put("adoption", action);
        result.put("messageId", metric.getMessageId());
        return result;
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

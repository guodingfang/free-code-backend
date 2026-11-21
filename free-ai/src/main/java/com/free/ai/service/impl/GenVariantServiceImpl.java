package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenVariant;
import com.free.ai.repository.AiGenVariantRepository;
import com.free.ai.service.GenVariantService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 变体管理实现。
 * <p>
 * 自动裁决的判据刻意保守：只有「错误数或警告数确实变少」才采纳。
 * 指标持平或变差一律淘汰 —— 一个不会让系统变差的机制，才敢常开。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GenVariantServiceImpl implements GenVariantService {

    public static final String STATUS_DRAFT = "draft";
    public static final String STATUS_TESTING = "testing";
    public static final String STATUS_ADOPTED = "adopted";
    public static final String STATUS_REJECTED = "rejected";
    public static final String STATUS_RETIRED = "retired";

    private final AiGenVariantRepository repository;
    private final AiProperties properties;

    @Override
    public AiGenVariant propose(String scope, String content, String reason) {
        if (!StringUtils.hasText(content)) {
            throw new IllegalArgumentException("content 不能为空");
        }
        AiGenVariant variant = new AiGenVariant();
        variant.setScope(StringUtils.hasText(scope) ? scope : "PROMPT_FRAGMENT");
        variant.setContent(content.trim());
        variant.setStatus(STATUS_DRAFT);
        variant.setReason(reason);
        variant.setVersion(nextVersion());
        variant.setCreatedAt(LocalDateTime.now());
        repository.save(variant);
        log.info("变体候选已创建 id={} scope={} reason={}", variant.getId(), variant.getScope(), reason);
        return variant;
    }

    private int nextVersion() {
        return (int) repository.count() + 1;
    }

    @Override
    public List<AiGenVariant> list(String status) {
        if (!StringUtils.hasText(status)) {
            return repository.findAllByOrderByCreatedAtDesc();
        }
        return repository.findByStatusOrderByCreatedAtDesc(status);
    }

    @Override
    public AiGenVariant detail(String id) {
        return repository.findById(id).orElse(null);
    }

    @Override
    public AiGenVariant decide(String id, String action, String by) {
        AiGenVariant variant = repository.findById(id).orElse(null);
        if (variant == null) {
            throw new IllegalArgumentException("变体不存在");
        }
        String target = switch (action == null ? "" : action) {
            case "adopt" -> STATUS_ADOPTED;
            case "reject" -> STATUS_REJECTED;
            case "retire" -> STATUS_RETIRED;
            case "test" -> STATUS_TESTING;
            default -> throw new IllegalArgumentException("未知动作: " + action);
        };
        variant.setStatus(target);
        variant.setDecidedBy(StringUtils.hasText(by) ? by : "manual");
        variant.setDecidedAt(LocalDateTime.now());
        repository.save(variant);
        log.info("变体状态变更 id={} → {} by={}", id, target, variant.getDecidedBy());
        return variant;
    }

    @Override
    public List<String> adoptedContents() {
        AiProperties.Variants config = properties.getVariants();
        if (config == null || !config.isEnabled()) {
            return List.of();
        }
        List<AiGenVariant> adopted = repository.findByStatusOrderByCreatedAtDesc(STATUS_ADOPTED);
        List<String> result = new ArrayList<>();
        int totalChars = 0;
        int max = Math.max(1, config.getMaxAdopted());
        for (int index = adopted.size() - 1; index >= 0 && result.size() < max; index--) {
            String content = adopted.get(index).getContent();
            if (!StringUtils.hasText(content)) {
                continue;
            }
            if (totalChars + content.length() > config.getMaxInjectChars()) {
                break;
            }
            result.add(content);
            totalChars += content.length();
        }
        return result;
    }

    @Override
    public Map<String, Object> recordAbResult(String id, Map<String, Integer> baseline,
                                              Map<String, Integer> candidate, boolean autoDecide) {
        AiGenVariant variant = repository.findById(id).orElse(null);
        if (variant == null) {
            throw new IllegalArgumentException("变体不存在");
        }
        int baseErrors = intOf(baseline, "errorCount");
        int baseWarnings = intOf(baseline, "warningCount");
        int candErrors = intOf(candidate, "errorCount");
        int candWarnings = intOf(candidate, "warningCount");
        // 正数表示候选更好（错误/警告更少）
        int errorDelta = baseErrors - candErrors;
        int warningDelta = baseWarnings - candWarnings;

        variant.setBaselineMetricJson(toJson(baseline));
        variant.setCandidateMetricJson(toJson(candidate));
        variant.setDeltaJson(toJson(Map.of("errorDelta", errorDelta, "warningDelta", warningDelta)));
        variant.setLastEvaluatedAt(LocalDateTime.now());
        variant.setStatus(STATUS_TESTING);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("errorDelta", errorDelta);
        result.put("warningDelta", warningDelta);

        if (autoDecide) {
            int threshold = properties.getVariants() == null
                    ? 1 : Math.max(1, properties.getVariants().getAdoptThreshold());
            boolean better = errorDelta >= threshold || warningDelta >= threshold;
            // 任一指标变差就淘汰：宁可错过，也不要引入回退
            boolean worse = errorDelta < 0 || warningDelta < 0;
            if (better && !worse) {
                variant.setStatus(STATUS_ADOPTED);
                variant.setDecidedBy("auto");
                variant.setDecidedAt(LocalDateTime.now());
                result.put("decision", STATUS_ADOPTED);
            } else {
                variant.setStatus(STATUS_REJECTED);
                variant.setDecidedBy("auto");
                variant.setDecidedAt(LocalDateTime.now());
                result.put("decision", STATUS_REJECTED);
                result.put("why", worse ? "有指标变差，自动淘汰" : "提升未达阈值，自动淘汰");
            }
            log.info("变体 A/B 自动裁决 id={} decision={} errorDelta={} warningDelta={}",
                    id, variant.getStatus(), errorDelta, warningDelta);
        }
        repository.save(variant);
        result.put("status", variant.getStatus());
        return result;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (String status : List.of(STATUS_DRAFT, STATUS_TESTING, STATUS_ADOPTED,
                    STATUS_REJECTED, STATUS_RETIRED)) {
                counts.put(status, repository.findByStatusOrderByCreatedAtDesc(status).size());
            }
            result.put("counts", counts);
            result.put("total", counts.values().stream().mapToInt(Integer::intValue).sum());
            result.put("injectEnabled", properties.getVariants() != null
                    && properties.getVariants().isEnabled());
        } catch (RuntimeException e) {
            log.warn("变体统计失败: {}", e.getMessage());
            result.put("counts", Map.of());
            result.put("total", 0);
            result.put("injectEnabled", false);
        }
        return result;
    }

    private static int intOf(Map<String, Integer> map, String key) {
        if (map == null) {
            return 0;
        }
        Integer value = map.get(key);
        return value == null ? 0 : value;
    }

    private static String toJson(Map<String, Integer> map) {
        StringBuilder builder = new StringBuilder("{");
        if (map != null) {
            boolean first = true;
            for (Map.Entry<String, Integer> entry : map.entrySet()) {
                if (!first) {
                    builder.append(',');
                }
                builder.append('"').append(entry.getKey()).append("\":").append(entry.getValue());
                first = false;
            }
        }
        return builder.append('}').toString();
    }
}

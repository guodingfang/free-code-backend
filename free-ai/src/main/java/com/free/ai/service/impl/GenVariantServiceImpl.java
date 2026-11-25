package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiEvalRunTask;
import com.free.ai.model.document.AiGenVariant;
import com.free.ai.repository.AiEvalRunTaskRepository;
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
    /**
     * 用于判断"这个变体是否正在跑 A/B"。
     * <p>
     * 为什么不放到 controller 里判：裁决的并发保护属于业务规则，
     * 任何调用方（页面 / 脚本 / curl）都必须受同一条约束管。
     */
    private final AiEvalRunTaskRepository runTaskRepository;

    /**
     * 该变体是否正在 A/B（queued 或 running 的 ab 任务）。
     * <p>
     * `queued` 也要算：任务已排队但 runner 还没领，此时人点采纳同样会与后续自动裁决冲突。
     */
    private boolean abRunning(String variantId) {
        if (!StringUtils.hasText(variantId)) {
            return false;
        }
        try {
            for (AiEvalRunTask task : runTaskRepository.findByStatusIn(List.of("queued", "running"))) {
                if (AiEvalRunTask.MODE_AB.equals(task.getMode())
                        && variantId.equals(task.getVariantId())) {
                    return true;
                }
            }
        } catch (RuntimeException e) {
            // 查不到就放行：宁可让人工裁决生效，也不要因为一次查询失败把按钮变成永远不可用
            log.warn("检查变体 A/B 运行状态失败，放行人工裁决: {}", e.getMessage());
        }
        return false;
    }

    @Override
    public boolean isAbRunning(String variantId) {
        return abRunning(variantId);
    }

    @Override
    public AiGenVariant propose(String scope, String content, String reason) {
        if (!StringUtils.hasText(content)) {
            throw new IllegalArgumentException("content 不能为空");
        }
        assertMeaningful(content.trim());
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

    /**
     * 变体正文必须含可读字符。
     * <p>
     * <b>为什么必须校验</b>：这些内容会拼进每一次生成的 prompt。实测踩到过 ——
     * 用 PowerShell 调 propose 时中文被编码丢失，写进了 33 个 `?`；
     * A/B 跑完按指标自动采纳（问号不影响校验错误数，所以"看起来无害"），
     * 于是这条垃圾变体开始注入**所有**生产生成，而页面上只显示一串问号。
     * <p>
     * 判据用 {@code isLetterOrDigit}：中文与英文字母/数字都算有效，
     * 而 `?`、`***`、`...`、纯空白这类"没有任何字面含义"的内容会被拒。
     */
    private static void assertMeaningful(String content) {
        for (int index = 0; index < content.length(); index++) {
            if (Character.isLetterOrDigit(content.charAt(index))) {
                return;
            }
        }
        throw new IllegalArgumentException(
                "content 里没有任何可读字符（只有符号/问号/空白），"
                        + "很可能是调用方编码问题。它会被注入所有生成的 prompt，必须拒绝。收到: ["
                        + (content.length() > 40 ? content.substring(0, 40) + "…" : content) + "]");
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
        // ⚠️ 这里**不**拦"A/B 进行中"。
        // 一开始我在这里拒绝裁决，结果把 runner 自己卡死了：A/B 流程本来就要
        // `test`（基线臂）→ `adopt`（候选臂）→ `test`（回退），这三个动作都是 runner 自己发的。
        // 正确做法是反过来 —— 允许人工随时裁决，但让**自动裁决不覆盖人工决定**，
        // 见 recordAbResult 里的 `humanDecidedDuringAb` 判断。
        //
        // 但**采纳前必须校验内容可读**：采纳是真正会把正文拼进每一次生成的动作。
        // 库里可能已有历史垃圾数据（实测有过 33 个 `?`），
        // 在这里拦一道，比等它污染了生产再去下架便宜得多。
        if (STATUS_ADOPTED.equals(target)) {
            assertMeaningful(variant.getContent() == null ? "" : variant.getContent().trim());
        }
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

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("errorDelta", errorDelta);
        result.put("warningDelta", warningDelta);

        // 人的决定优先于自动裁决。
        // <p>
        // 场景：候选臂期间变体状态**本来就是 adopted**（注入所需），页面看起来像"已采纳"，
        // 人可能在这期间手动裁决。此时 A/B 跑完再按指标自动判一遍就会**覆盖人的决定**。
        // 实测踩到过：17:12 admin 点采纳，17:20 自动裁决按 warningDelta 判成 rejected。
        // <p>
        // 判据：`decidedBy` 不是 auto 且裁决时间在近期（A/B 期间），就认为人工已介入。
        // 这里不用"任务 startedAt"是因为 recordAbResult 拿不到任务，改用"最近 2 小时内"这个
        // 足够覆盖一次 A/B 的窗口 —— 误判代价只是跳过自动裁决（保守方向），不会做错事。
        boolean humanDecided = variant.getDecidedBy() != null
                && !"auto".equals(variant.getDecidedBy())
                && variant.getDecidedAt() != null
                && variant.getDecidedAt().isAfter(LocalDateTime.now().minusHours(2))
                && !STATUS_TESTING.equals(variant.getStatus());
        if (autoDecide && humanDecided) {
            result.put("decision", variant.getStatus());
            result.put("why", "A/B 期间已被人工裁决（" + variant.getDecidedBy()
                    + "），自动裁决不覆盖");
            log.info("变体 A/B 自动裁决跳过 id={}：已被 {} 人工裁决为 {}",
                    id, variant.getDecidedBy(), variant.getStatus());
            repository.save(variant);
            result.put("status", variant.getStatus());
            return result;
        }
        // 只有真正跑完自动裁决时才把状态重置为 testing（否则会把人工状态抹掉）
        variant.setStatus(STATUS_TESTING);

        if (autoDecide) {
            int threshold = properties.getVariants() == null
                    ? 1 : Math.max(1, properties.getVariants().getAdoptThreshold());
            boolean better = errorDelta >= threshold || warningDelta >= threshold;
            // 任一指标变差就淘汰：宁可错过，也不要引入回退
            boolean worse = errorDelta < 0 || warningDelta < 0;
            if (better && !worse) {
                // 自动采纳同样是"会注入所有生成"的动作，内容不可读就**不能**采纳。
                // 实测踩到过：内容全是 `?` 的变体因为"问号不影响校验错误数"而通过了 A/B，
                // 被自动采纳后开始污染每一次生成，页面只显示一串问号。
                String content = variant.getContent() == null ? "" : variant.getContent().trim();
                boolean readable = content.codePoints()
                        .anyMatch(codePoint -> Character.isLetterOrDigit(codePoint));
                if (!readable) {
                    variant.setStatus(STATUS_REJECTED);
                    variant.setDecidedBy("auto");
                    variant.setDecidedAt(LocalDateTime.now());
                    result.put("decision", STATUS_REJECTED);
                    result.put("why", "内容没有任何可读字符（疑似编码问题），拒绝采纳");
                    log.warn("变体 A/B 指标达标但内容不可读，拒绝采纳 id={} content=[{}]",
                            id, content.length() > 40 ? content.substring(0, 40) + "…" : content);
                } else {
                    variant.setStatus(STATUS_ADOPTED);
                    variant.setDecidedBy("auto");
                    variant.setDecidedAt(LocalDateTime.now());
                    result.put("decision", STATUS_ADOPTED);
                }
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

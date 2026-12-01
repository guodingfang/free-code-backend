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
 * <b>A/B 已移除</b>（2026-11-30）。原设计是「跑两臂、按错误数/警告数自动裁决」，
 * 实测判不出来：11 条题时 1 条 = 9pt，而模型同题三轮会 4/11、9/11、7/11 波动（spread=5），
 * 两臂差值落在噪声里；一次全量还要 40 万 token、半小时以上。
 * <p>
 * 现在变体只有一条路：人写 → 人看 → 人决定。状态机简化为
 * {@code draft → adopted / rejected → retired}，没有"验证中"这种中间态。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GenVariantServiceImpl implements GenVariantService {

    public static final String STATUS_DRAFT = "draft";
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
            default -> throw new IllegalArgumentException(
                    "未知动作: " + action + "（只支持 adopt / reject / retire）");
        };
        // **采纳前必须校验内容可读**：采纳是真正会把正文拼进每一次生成的动作。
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
    public List<AiGenVariant> adoptedVariants() {
        AiProperties.Variants config = properties.getVariants();
        if (config == null || !config.isEnabled()) {
            return List.of();
        }
        List<AiGenVariant> adopted = repository.findByStatusOrderByCreatedAtDesc(STATUS_ADOPTED);
        List<AiGenVariant> result = new ArrayList<>();
        int totalChars = 0;
        int max = Math.max(1, config.getMaxAdopted());
        // 倒序遍历：库按 createdAt 倒序返回，倒着走就是从旧到新 ——
        // 越早采纳的越先注入，模型的"最近要求"才是最后那几条
        for (int index = adopted.size() - 1; index >= 0 && result.size() < max; index--) {
            AiGenVariant variant = adopted.get(index);
            String content = variant.getContent();
            if (!StringUtils.hasText(content)) {
                continue;
            }
            if (totalChars + content.length() > config.getMaxInjectChars()) {
                break;
            }
            result.add(variant);
            totalChars += content.length();
        }
        return result;
    }

    @Override
    public List<String> adoptedContents() {
        List<String> contents = new ArrayList<>();
        for (AiGenVariant variant : adoptedVariants()) {
            contents.add(variant.getContent());
        }
        return contents;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (String status : List.of(STATUS_DRAFT, STATUS_ADOPTED,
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
}

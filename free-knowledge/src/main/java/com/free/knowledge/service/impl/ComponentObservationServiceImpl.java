package com.free.knowledge.service.impl;

import com.free.knowledge.mapper.RqComponentCapabilityMapper;
import com.free.knowledge.model.document.ComponentObservationDoc;
import com.free.knowledge.model.dto.ComponentObservationIngestDTO;
import com.free.knowledge.model.entity.ComponentContract;
import com.free.knowledge.model.entity.RqComponentCapability;
import com.free.knowledge.repository.ComponentObservationRepository;
import com.free.knowledge.service.ComponentObservationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 组件观测的存储与偏差对比。
 * <p>
 * 幂等语义：同一 (componentType, propPath) 反复上报是**覆盖**而不是累加 ——
 * 挖掘脚本每次都扫全量语料，累加会让样本数越跑越虚。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ComponentObservationServiceImpl implements ComponentObservationService {

    /** 判断「主类型」时要求的最小占比：混着写的属性不该被当成确定结论 */
    private static final double DOMINANT_RATIO = 0.8;
    private static final int MAX_INGEST_ITEMS = 5000;
    /**
     * 偏差报告的最小样本数。与 {@code /knowledge/conflicts} 的默认值保持一致，
     * 否则看板上的 conflictCount 与点进去的列表对不上。
     */
    private static final int DEFAULT_MIN_SAMPLES = 3;
    /** 人工或 registry 写入的契约是权威来源，自纠错不得覆盖 */
    private static final Set<String> CONTRACT_OWNED_SOURCES = Set.of("registry", "manual");

    private final ComponentObservationRepository repository;
    private final RqComponentCapabilityMapper capabilityMapper;

    @Override
    public Map<String, Object> ingest(ComponentObservationIngestDTO dto) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (dto == null || dto.getItems() == null || dto.getItems().isEmpty()) {
            result.put("written", 0);
            result.put("skipped", 0);
            return result;
        }
        List<ComponentObservationIngestDTO.Item> items = dto.getItems();
        int limit = Math.min(items.size(), MAX_INGEST_ITEMS);
        int written = 0;
        int skipped = 0;
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < limit; i++) {
            ComponentObservationIngestDTO.Item item = items.get(i);
            if (item == null || !StringUtils.hasText(item.getComponentType())
                    || !StringUtils.hasText(item.getPropPath())
                    || item.getTypeCounts() == null || item.getTypeCounts().isEmpty()) {
                skipped++;
                continue;
            }
            try {
                upsert(item, now);
                written++;
            } catch (RuntimeException e) {
                skipped++;
                log.warn("组件观测写入失败 type={} prop={}: {}",
                        item.getComponentType(), item.getPropPath(), e.getMessage());
            }
        }
        if (items.size() > MAX_INGEST_ITEMS) {
            log.warn("组件观测上报超上限，已截断：{} > {}", items.size(), MAX_INGEST_ITEMS);
        }
        result.put("written", written);
        result.put("skipped", skipped);
        result.put("truncated", items.size() > MAX_INGEST_ITEMS);
        return result;
    }

    private void upsert(ComponentObservationIngestDTO.Item item, LocalDateTime now) {
        ComponentObservationDoc doc = repository.findByComponentTypeAndPropPath(
                item.getComponentType(), item.getPropPath());
        boolean created = doc == null;
        if (created) {
            doc = new ComponentObservationDoc();
            doc.setComponentType(item.getComponentType());
            doc.setPropPath(item.getPropPath());
            doc.setFirstObservedAt(now);
        }
        Map<String, Integer> counts = new HashMap<>(item.getTypeCounts());
        doc.setTypeCounts(counts);
        doc.setSampleCount(item.getSampleCount() != null
                ? item.getSampleCount()
                : counts.values().stream().mapToInt(Integer::intValue).sum());
        String declared = StringUtils.hasText(item.getDeclaredType())
                ? item.getDeclaredType().toLowerCase()
                : null;
        doc.setDeclaredType(declared);
        doc.setDominantType(dominantType(counts));
        doc.setLastObservedAt(now);
        repository.save(doc);
    }

    /**
     * 主类型：占比达到 {@link #DOMINANT_RATIO} 才算数，否则返回 null（表示「写法混乱」）。
     * <p>
     * 这个门槛很重要：一个属性 50% 写 string、50% 写 integer，
     * 不代表契约错了，而是这个属性的用法本身有歧义，不该据此改契约。
     */
    private String dominantType(Map<String, Integer> counts) {
        if (counts == null || counts.isEmpty()) {
            return null;
        }
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        if (total <= 0) {
            return null;
        }
        Map.Entry<String, Integer> top = counts.entrySet().stream()
                .max(Comparator.comparingInt(Map.Entry::getValue))
                .orElse(null);
        if (top == null) {
            return null;
        }
        return (double) top.getValue() / total >= DOMINANT_RATIO ? top.getKey() : null;
    }

    @Override
    public List<Map<String, Object>> conflicts(int minSamples, int limit) {
        int threshold = Math.max(1, minSamples);
        int cap = Math.max(1, Math.min(limit, 500));
        List<ComponentObservationDoc> rows = repository.findTop500ByOrderBySampleCountDesc();
        // 声明类型以**当前契约**为准，而不是上报时的快照：
        // 修正过契约之后，快照还停在旧值，报告会一直报已经不存在的偏差。
        Map<String, String> liveDeclared = liveDeclaredTypes();
        List<Map<String, Object>> result = new ArrayList<>();
        for (ComponentObservationDoc row : rows) {
            if (result.size() >= cap) {
                break;
            }
            String declared = liveDeclared.getOrDefault(
                    row.getComponentType() + "." + row.getPropPath(), row.getDeclaredType());
            String dominant = row.getDominantType();
            if (declared == null || dominant == null || declared.equals(dominant)) {
                continue;
            }
            if (row.getSampleCount() < threshold) {
                continue;
            }
            // 已知的类型族等价视为一致（number 接受 integer），避免制造噪音
            if (sameFamily(declared, dominant)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("componentType", row.getComponentType());
            item.put("propPath", row.getPropPath());
            item.put("declaredType", declared);
            item.put("observedType", dominant);
            item.put("sampleCount", row.getSampleCount());
            item.put("typeCounts", row.getTypeCounts());
            item.put("hint", hint(declared, dominant));
            result.add(item);
        }
        return result;
    }

    /** 当前契约里的「组件.属性 → 类型」映射；读取失败返回空表（退回上报时快照） */
    private Map<String, String> liveDeclaredTypes() {
        Map<String, String> result = new HashMap<>();
        try {
            List<RqComponentCapability> capabilities = capabilityMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<RqComponentCapability>()
                            .eq("deleted", 0));
            for (RqComponentCapability capability : capabilities) {
                ComponentContract contract = capability.getContract();
                if (contract == null || contract.getProps() == null) {
                    continue;
                }
                for (Map.Entry<String, Object> entry : contract.getProps().entrySet()) {
                    if (entry.getValue() instanceof Map<?, ?> descriptor) {
                        Object type = descriptor.get("type");
                        if (type instanceof String text && !text.isBlank()) {
                            result.put(capability.getType() + "." + entry.getKey(),
                                    text.toLowerCase());
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("读取当前契约类型失败，偏差报告退回上报快照: {}", e.getMessage());
        }
        return result;
    }

    private static boolean sameFamily(String declared, String observed) {
        return compatible(declared, observed);
    }

    /**
     * 「实测类型」能否被「声明类型」接受。
     * <p>
     * 必须与校验器 {@code ComponentPropsChecker.matchesType} 的口径一致，否则报告全是噪音：
     * 校验器里 {@code number} 接受 {@code isNumber()}（整数也算），
     * 所以「声明 number、实测 integer」**不是偏差**，报出来只会淹没真问题。
     * <p>
     * 第一次跑这份报告时，87 条 {@code Col.span}、27 条 {@code Row.gutter} 全是
     * number/integer 的假偏差，把真正的 {@code Title.level} / {@code Pagination.pageSize}
     * 挤到了后面 —— 那正是要避免的误报。
     */
    private static boolean compatible(String declared, String observed) {
        String decl = family(declared);
        String obs = family(observed);
        if (decl.equals(obs)) {
            return true;
        }
        // 与校验器一致：number 接受整数
        return "number".equals(decl) && "integer".equals(obs);
    }

    private static String family(String type) {
        return switch (type) {
            case "int", "long" -> "integer";
            case "float", "double" -> "number";
            case "bool" -> "boolean";
            default -> type;
        };
    }

    private static String hint(String declared, String observed) {
        return "契约声明 " + declared + "，但 " + "模型实际几乎总是写 " + observed
                + "；多半是契约派生错了（控件推断与实际取值不符），应改契约而不是改提示词";
    }

    @Override
    public Map<String, Object> reconcile(int minSamples) {
        int threshold = Math.max(3, minSamples);
        Map<String, Object> result = new LinkedHashMap<>();
        List<Map<String, Object>> changes = new ArrayList<>();
        int skippedWithEnum = 0;
        int skippedSource = 0;

        List<ComponentObservationDoc> rows = repository.findTop500ByOrderBySampleCountDesc();
        // 按组件分组，一个组件只查一次库、只存一次
        Map<String, List<ComponentObservationDoc>> byType = new LinkedHashMap<>();
        for (ComponentObservationDoc row : rows) {
            byType.computeIfAbsent(row.getComponentType(), key -> new ArrayList<>()).add(row);
        }

        for (Map.Entry<String, List<ComponentObservationDoc>> entry : byType.entrySet()) {
            String type = entry.getKey();
            RqComponentCapability capability;
            try {
                capability = capabilityMapper.selectOne(
                        new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<RqComponentCapability>()
                                .eq("type", type).eq("deleted", 0).last("LIMIT 1"));
            } catch (RuntimeException e) {
                log.warn("契约修正跳过 {}：读取能力表失败 {}", type, e.getMessage());
                continue;
            }
            if (capability == null || capability.getContract() == null
                    || capability.getContract().getProps() == null) {
                continue;
            }
            // 人工或 registry 写入的契约一律不动 —— 那是权威来源，不是推测
            if (CONTRACT_OWNED_SOURCES.contains(capability.getSchemaSource())) {
                skippedSource += entry.getValue().size();
                continue;
            }
            ComponentContract contract = capability.getContract();
            boolean dirty = false;
            for (ComponentObservationDoc row : entry.getValue()) {
                if (row.getSampleCount() < threshold || row.getDominantType() == null) {
                    continue;
                }
                String declared = row.getDeclaredType();
                String observed = row.getDominantType();
                if (declared == null || compatible(declared, observed)) {
                    continue;
                }
                Object raw = contract.getProps().get(row.getPropPath());
                if (!(raw instanceof Map<?, ?> descriptor)) {
                    continue;
                }
                // 带 enum 的属性类型与枚举一致，是可信的；模型写错要靠提示词纠正
                if (descriptor.get("enum") != null) {
                    skippedWithEnum++;
                    continue;
                }
                // 只改「由控件推断出的 string」这类没有权威依据的声明
                if (!"string".equals(family(declared))) {
                    continue;
                }
                if (!isPrimitive(observed)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> mutable = (Map<String, Object>) descriptor;
                mutable.put("type", family(observed));
                dirty = true;
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("componentType", type);
                change.put("propPath", row.getPropPath());
                change.put("from", declared);
                change.put("to", family(observed));
                change.put("sampleCount", row.getSampleCount());
                change.put("typeCounts", row.getTypeCounts());
                changes.add(change);
            }
            if (dirty) {
                try {
                    capabilityMapper.updateById(capability);
                } catch (RuntimeException e) {
                    log.warn("契约修正写回失败 {}: {}", type, e.getMessage());
                }
            }
        }

        result.put("changed", changes.size());
        result.put("changes", changes);
        result.put("skippedWithEnum", skippedWithEnum);
        result.put("skippedOwnedSource", skippedSource);
        result.put("minSamples", threshold);
        return result;
    }

    private static boolean isPrimitive(String type) {
        return switch (family(type)) {
            case "string", "integer", "number", "boolean" -> true;
            default -> false;
        };
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            List<ComponentObservationDoc> rows = repository.findTop500ByOrderBySampleCountDesc();
            Map<String, String> liveDeclared = liveDeclaredTypes();
            Set<String> types = new HashSet<>();
            int conflicts = 0;
            long samples = 0;
            for (ComponentObservationDoc row : rows) {
                types.add(row.getComponentType());
                samples += row.getSampleCount();
                String declared = liveDeclared.getOrDefault(
                        row.getComponentType() + "." + row.getPropPath(), row.getDeclaredType());
                String dominant = row.getDominantType();
                if (declared != null && dominant != null && !compatible(declared, dominant)
                        && row.getSampleCount() >= DEFAULT_MIN_SAMPLES) {
                    conflicts++;
                }
            }
            result.put("observationCount", rows.size());
            result.put("componentCount", types.size());
            result.put("sampleTotal", samples);
            result.put("conflictCount", conflicts);
        } catch (RuntimeException e) {
            log.warn("组件观测统计失败: {}", e.getMessage());
            result.put("observationCount", 0);
            result.put("componentCount", 0);
            result.put("sampleTotal", 0);
            result.put("conflictCount", 0);
        }
        return result;
    }
}

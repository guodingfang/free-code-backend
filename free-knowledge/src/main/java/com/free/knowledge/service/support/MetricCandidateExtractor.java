package com.free.knowledge.service.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.mapper.RqMetricMapper;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.entity.RqMetric;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 待建指标候选抽取（规则版）。
 * <p>
 * 只从正文里「猜」候选名，不创建指标：
 * <ul>
 *   <li>显式写法「指标：XXX」置信度 0.90；</li>
 *   <li>metric_def 类切块里的后缀词（XX率 / XX量 / XX均价…）0.80；</li>
 *   <li>普通段落里的后缀词 0.65；</li>
 *   <li>同一文档重复出现按次数加成，最高 0.95。</li>
 * </ul>
 * 与已有指标（名称 / 编码）重复的候选会被丢弃；单篇最多 100 条。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MetricCandidateExtractor {

    private static final int MAX_CHUNKS = 300;
    private static final int MAX_METRICS = 500;
    private static final int MAX_CANDIDATES = 100;
    private static final int MAX_SNIPPET = 500;
    private static final int MAX_NAME_CHARS = 40;
    private static final int MIN_NAME_CHARS = 2;

    /** 名称允许的字符（中文、字母、数字、常见括号与连接符） */
    private static final String NAME_CHARS = "[\\u4e00-\\u9fa5A-Za-z0-9（）()·_\\-]";

    private static final Pattern EXPLICIT = Pattern.compile(
            "(?:指标名称|指标|度量)\\s*[：:]\\s*(" + NAME_CHARS + "{2,40})");

    /** 后缀词：必须从分句边界开始，避免把整句话吞进来 */
    private static final Pattern SUFFIX = Pattern.compile(
            "(?:^|[，。；：、,.\\s（(])(" + NAME_CHARS
                    + "{2,20}?(?:率|量|均价|余额|金额|占比|比例|指数|单价|总量|收入|成本|利润|规模|增速|笔数|户数|天数))");

    /** 需要从候选名开头剥掉的常见修饰词（按长度倒序匹配） */
    private static final List<String> NOISE_PREFIXES = List.of(
            "本需求", "本方案", "本报告", "本页面", "本期", "本月", "本年", "该指标",
            "指标名称", "指标为", "指标是", "指标", "度量",
            "该",
            "本", "此", "其中", "以及", "包括", "包含", "使用", "采用", "按照", "根据", "通过",
            "实现", "支持", "新增", "优化", "提升", "降低", "达到", "完成", "确保", "保障",
            "主要", "重点", "相关", "上述", "以下", "如下", "关注", "统计", "计算", "监测",
            "考核", "分析", "展示", "查询", "筛选", "和", "与", "及", "的", "为", "是", "指");

    /** 明显不是指标的词 */
    private static final Set<String> BLACKLIST = Set.of(
            "数量", "质量", "流量", "容量", "重量", "力量", "能量", "概率",
            "尽量", "大量", "少量", "变量", "分量", "含量", "限量", "增量率");

    private static final List<String> UNIT_SUFFIXES = List.of(
            "均价", "单价", "余额", "金额", "收入", "成本", "利润", "总量",
            "率", "占比", "比例", "指数", "规模", "增速", "笔数", "户数", "天数", "量");

    private final RqChunkMapper chunkMapper;
    private final RqMetricMapper metricMapper;

    /**
     * 抽取并过滤候选。返回结果已按置信度倒序、最多 100 条。
     */
    public List<Candidate> extract(Long documentId, Integer version) {
        if (documentId == null || version == null || version <= 0) {
            return List.of();
        }
        List<RqChunk> chunks = chunkMapper.selectList(new LambdaQueryWrapper<RqChunk>()
                .eq(RqChunk::getDocumentId, documentId)
                .eq(RqChunk::getVersion, version)
                .orderByAsc(RqChunk::getChunkNo)
                .last("LIMIT " + MAX_CHUNKS));
        if (chunks.isEmpty()) {
            return List.of();
        }
        ExistingMetrics existing = loadExistingMetrics();
        Map<String, Candidate> merged = new LinkedHashMap<>();
        for (RqChunk chunk : chunks) {
            for (TextCandidate textCandidate : fromText(chunk.getText(), chunk.getChunkType())) {
                if (existing.contains(textCandidate.normalizedName())) {
                    continue;
                }
                Candidate current = merged.get(textCandidate.normalizedName());
                if (current == null) {
                    merged.put(textCandidate.normalizedName(), new Candidate(
                            textCandidate.name(), textCandidate.normalizedName(),
                            textCandidate.unitHint(), textCandidate.snippet(),
                            textCandidate.confidence(), 1, chunk.getId()));
                } else {
                    merged.put(textCandidate.normalizedName(), current.merge(
                            textCandidate.confidence(), chunk.getId()));
                }
            }
        }
        List<Candidate> result = new ArrayList<>(merged.values());
        result.sort(Comparator.comparing(Candidate::confidence).reversed());
        return result.size() > MAX_CANDIDATES ? result.subList(0, MAX_CANDIDATES) : result;
    }

    // ---------------------------------------------------------------- 纯文本规则（可单测）

    /**
     * 从一段正文抽取候选；同一段内按归一化名称去重，保留最高置信度。
     */
    public static List<TextCandidate> fromText(String text, String chunkType) {
        if (!StringUtils.hasText(text)) {
            return List.of();
        }
        boolean metricDef = KnowledgeConstants.CHUNK_METRIC_DEF.equals(chunkType);
        Map<String, TextCandidate> found = new LinkedHashMap<>();

        Matcher explicit = EXPLICIT.matcher(text);
        while (explicit.find()) {
            String name = cleanName(explicit.group(1));
            if (!isAcceptable(name)) {
                continue;
            }
            mergeText(found, name, 0.90, explicit.start(1), text);
        }

        Matcher suffix = SUFFIX.matcher(text);
        while (suffix.find()) {
            String name = cleanName(suffix.group(1));
            if (!isAcceptable(name)) {
                continue;
            }
            mergeText(found, name, metricDef ? 0.80 : 0.65, suffix.start(1), text);
        }
        return new ArrayList<>(found.values());
    }

    private static void mergeText(Map<String, TextCandidate> found, String name,
                                  double baseConfidence, int matchStart, String text) {
        String normalized = normalize(name);
        if (normalized.isEmpty()) {
            return;
        }
        String unit = guessUnit(name);
        String snippet = snippetAround(text, matchStart, name.length());
        TextCandidate current = found.get(normalized);
        if (current == null || baseConfidence > current.confidence().doubleValue()) {
            found.put(normalized, new TextCandidate(name, normalized, unit, snippet,
                    BigDecimal.valueOf(baseConfidence).setScale(4, RoundingMode.HALF_UP)));
        }
    }

    /** 去掉开头修饰词、结尾标点，并限制长度 */
    static String cleanName(String raw) {
        if (raw == null) {
            return "";
        }
        String name = raw.trim();
        boolean changed = true;
        while (changed && name.length() > MIN_NAME_CHARS) {
            changed = false;
            for (String prefix : NOISE_PREFIXES) {
                if (name.startsWith(prefix) && name.length() - prefix.length() >= MIN_NAME_CHARS) {
                    name = name.substring(prefix.length()).trim();
                    changed = true;
                    break;
                }
            }
        }
        name = name.replaceAll("^[，。；：、,.\\s]+", "")
                .replaceAll("[，。；：、,.\\s]+$", "");
        return name.length() > MAX_NAME_CHARS ? name.substring(0, MAX_NAME_CHARS) : name;
    }

    static boolean isAcceptable(String name) {
        if (!StringUtils.hasText(name)) {
            return false;
        }
        String trimmed = name.trim();
        if (trimmed.length() < MIN_NAME_CHARS || trimmed.length() > MAX_NAME_CHARS) {
            return false;
        }
        if (BLACKLIST.contains(trimmed)) {
            return false;
        }
        // 纯数字 / 纯符号没有语义
        return trimmed.chars().anyMatch(Character::isLetter);
    }

    static String normalize(String name) {
        if (name == null) {
            return "";
        }
        return name.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s（）()【】\\[\\]、,，。.;；:：·_\\-]", "");
    }

    static String guessUnit(String name) {
        if (!StringUtils.hasText(name)) {
            return null;
        }
        // 去掉末尾括号注释（如「（月末）」「(月)」）再判断后缀
        String base = name.replaceAll("[（(][^（()）]*[）)]\\s*$", "").trim();
        for (String suffix : UNIT_SUFFIXES) {
            if (!base.endsWith(suffix)) {
                continue;
            }
            return switch (suffix) {
                case "率", "占比", "比例" -> "%";
                case "均价", "单价" -> "元";
                case "余额", "金额", "收入", "成本", "利润" -> "元";
                case "笔数" -> "笔";
                case "户数" -> "户";
                case "天数" -> "天";
                default -> null;
            };
        }
        return null;
    }

    static String snippetAround(String text, int start, int nameLength) {
        int from = Math.max(0, start - 80);
        int to = Math.min(text.length(), start + nameLength + 80);
        String snippet = text.substring(from, to).replaceAll("\\s+", " ").trim();
        return snippet.length() > MAX_SNIPPET ? snippet.substring(0, MAX_SNIPPET) : snippet;
    }

    // ---------------------------------------------------------------- 已有指标去重

    private ExistingMetrics loadExistingMetrics() {
        List<RqMetric> metrics = metricMapper.selectList(new LambdaQueryWrapper<RqMetric>()
                .orderByDesc(RqMetric::getUpdatedAt)
                .last("LIMIT " + MAX_METRICS));
        Set<String> names = new LinkedHashSet<>();
        Set<String> codes = new LinkedHashSet<>();
        for (RqMetric metric : metrics) {
            String name = normalize(metric.getName());
            if (!name.isEmpty()) {
                names.add(name);
            }
            if (StringUtils.hasText(metric.getCode())) {
                codes.add(metric.getCode().trim().toUpperCase(Locale.ROOT));
            }
        }
        return new ExistingMetrics(names, codes);
    }

    private record ExistingMetrics(Set<String> names, Set<String> codes) {
        boolean contains(String normalizedName) {
            if (normalizedName == null || normalizedName.isEmpty()) {
                return true;
            }
            if (codes.contains(normalizedName.toUpperCase(Locale.ROOT))) {
                return true;
            }
            for (String name : names) {
                if (name.equals(normalizedName)) {
                    return true;
                }
                // 名称互相包含且较短者至少 4 字，视为同一指标（避免「贷款余额」与「中长期贷款余额」重复建）
                if (name.length() >= 4 && normalizedName.length() >= 4
                        && (name.contains(normalizedName) || normalizedName.contains(name))) {
                    return true;
                }
            }
            return false;
        }
    }

    // ---------------------------------------------------------------- 结果模型

    public record TextCandidate(String name, String normalizedName, String unitHint,
                                String snippet, BigDecimal confidence) {
    }

    public record Candidate(String name, String normalizedName, String unitHint, String snippet,
                            BigDecimal confidence, int frequency, Long chunkId) {

        Candidate merge(BigDecimal otherConfidence, Long otherChunkId) {
            BigDecimal best = otherConfidence.compareTo(confidence) > 0 ? otherConfidence : confidence;
            // 重复出现加成：每次 +0.02，最多 +0.10，上限 0.95
            double boosted = Math.min(0.95, best.doubleValue() + 0.02 * frequency);
            return new Candidate(name, normalizedName, unitHint, snippet,
                    BigDecimal.valueOf(boosted).setScale(4, RoundingMode.HALF_UP),
                    frequency + 1, otherChunkId != null ? otherChunkId : chunkId);
        }
    }
}

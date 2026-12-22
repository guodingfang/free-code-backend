package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.mapper.RqPageIndexMapper;
import com.free.knowledge.model.document.GenExemplarDoc;
import com.free.knowledge.model.document.PageLogicDoc;
import com.free.knowledge.model.dto.PageReferenceQueryDTO;
import com.free.knowledge.model.entity.RqPageIndex;
import com.free.knowledge.model.vo.PageReferenceVO;
import com.free.knowledge.service.GenExemplarService;
import com.free.knowledge.service.PageReferenceService;
import com.free.knowledge.service.support.PageSchemaExtractor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 参考页面：从 MySQL 页面索引 + Mongo 页面逻辑快照里抽“怎么写页面”的骨架。
 * <p>
 * 安全边界：headers / interceptors / mockData / props / style 一律不返回；
 * 拦截器只保留 authRequired 布尔值，真实值不离开知识域。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PageReferenceServiceImpl implements PageReferenceService {

    private static final int MAX_PAGES = 5;
    private static final int DEFAULT_PAGES = 3;
    private static final int MAX_APIS = 20;
    private static final int MAX_DICTS = 20;
    private static final int MAX_VARIABLES = 30;
    private static final int MAX_ELEMENTS = 50;
    private static final int MAX_BINDINGS = 50;
    private static final int MAX_FIELDS = 30;

    private final RqPageIndexMapper pageIndexMapper;
    private final MongoTemplate mongoTemplate;
    private final KnowledgeProperties properties;
    private final GenExemplarService genExemplarService;
    private final PageSchemaExtractor schemaExtractor;

    @Override
    public List<PageReferenceVO> reference(PageReferenceQueryDTO dto) {
        int limit = dto == null || dto.getLimit() == null
                ? DEFAULT_PAGES : Math.min(Math.max(dto.getLimit(), 1), MAX_PAGES);
        String rawKeyword = dto == null || !StringUtils.hasText(dto.getQuery())
                ? null : dto.getQuery().trim();
        String keyword = rawKeyword != null && rawKeyword.length() > 100
                ? rawKeyword.substring(0, 100) : rawKeyword;
        Long moduleId = dto == null ? null : dto.getModuleId();

        List<PageReferenceVO> result = new ArrayList<>();
        // 先取已发布页面的骨架（权威），再用生成范例池补齐（覆盖面大得多）
        List<RqPageIndex> indexes = selectIndexes(keyword, moduleId, limit);
        // 去重键必须是 schema 指纹，不能是页面名：
        // 实测范例与已发布页面经常同名（都叫「营收总览」），按名字去重会把好范例直接丢掉，
        // 表现为「范例池有数据但生成时从不命中」。
        Set<String> seenHashes = new LinkedHashSet<>();
        for (RqPageIndex index : indexes) {
            PageLogicDoc logic = loadLogic(index);
            if (logic == null) {
                continue;
            }
            if (StringUtils.hasText(index.getSchemaHash())) {
                seenHashes.add(index.getSchemaHash());
            }
            result.add(toVO(index, logic));
        }
        // 已发布页面往往只有个位数，覆盖不了「按需求找相似页面」；
        // 范例池的 key 就是需求原文，正好补上这块。
        appendExemplars(result, seenHashes, keyword, moduleId, limit);
        return result;
    }

    /**
     * 用范例池补齐参考页面。
     * <p>
     * 范例的 schema 是完整 PageSchema，这里复用 {@link PageSchemaExtractor}
     * 抽成与 {@link PageLogicDoc} 同构的结构，再走同一个 {@code toVO}，
     * 保证「范例」与「已发布页面」在下游 prompt 里是同一种形状。
     */
    private void appendExemplars(List<PageReferenceVO> result, Set<String> seenHashes,
                                 String keyword, Long moduleId, int limit) {
        if (!StringUtils.hasText(keyword) || result.size() >= limit) {
            return;
        }
        List<GenExemplarDoc> exemplars;
        try {
            exemplars = genExemplarService.search(keyword, moduleId, limit - result.size());
        } catch (RuntimeException e) {
            log.warn("范例池检索失败，本次只用已发布页面: {}", e.getMessage());
            return;
        }
        int appended = 0;
        for (GenExemplarDoc exemplar : exemplars) {
            if (result.size() >= limit) {
                break;
            }
            if (!(exemplar.getSchema() instanceof Map<?, ?> rawSchema)) {
                continue;
            }
            Map<String, Object> schemaMap = new LinkedHashMap<>();
            rawSchema.forEach((key, value) -> schemaMap.put(String.valueOf(key), value));
            try {
                PageSchemaExtractor.Extracted extracted = schemaExtractor.extract(schemaMap);
                // 与已发布页面严格同一份 schema 才跳过（按指纹判断，不看名字）
                if (StringUtils.hasText(extracted.schemaHash())
                        && !seenHashes.add(extracted.schemaHash())) {
                    continue;
                }
                String name = StringUtils.hasText(extracted.pageName())
                        ? extracted.pageName() : "生成范例";
                RqPageIndex synthetic = new RqPageIndex();
                synthetic.setPageId(null);
                synthetic.setPageName(name);
                synthetic.setModuleId(exemplar.getModuleId());
                synthetic.setSchemaHash(extracted.schemaHash());
                synthetic.setComponentCount(extracted.componentCount());
                PageLogicDoc logic = new PageLogicDoc();
                logic.setPageId(null);
                logic.setVersion(extracted.version());
                logic.setSchemaHash(extracted.schemaHash());
                logic.setSummary(extracted.summary());
                logic.setElements(extracted.elements());
                logic.setApis(extracted.apis());
                logic.setDicts(extracted.dicts());
                logic.setVariables(extracted.variables());
                logic.setBindings(extracted.bindings());
                result.add(toVO(synthetic, logic));
                genExemplarService.markHit(exemplar);
                appended++;
            } catch (RuntimeException e) {
                log.debug("范例转参考页面失败 id={}: {}", exemplar.getId(), e.getMessage());
            }
        }
        if (appended > 0) {
            // 可核对证据：范例真的进了 prompt，否则「池子有数据但没用上」无法发现
            log.info("参考页面补入 {} 条生成范例（共 {} 条参考）", appended, result.size());
        }
    }

    /**
     * 选出这次生成要参考哪些页面。
     * <p>
     * 有需求原文时走 ngram 全文索引（{@code ft_page_summary}），按相关度取；
     * 没有原文（只有 moduleId）时才允许按模块取最近索引的页面——那时「最近」至少不算错，
     * 因为没有可比对的需求。
     * <p>
     * ⚠️ 关键：**有原文但零命中时返回空，不回退到「最近 N 个」**。
     * 旧实现回退了，于是每轮生成都给模型 3 个碰巧最近索引、与需求无关的页面当范例，
     * 这会把模型往错误写法上带。宁可没有示例，也不要错误的示例。
     */
    /**
     * 需求里没有区分度的通用词。ngram 只看 2-gram 是否出现，不看语义，
     * 因此「系统里有哪些组件」会因为摘要里的"组件"二字命中任何页面。
     * <p>
     * 只剔除**纯功能词**（不含任何业务含义的），保留「营收 / 明细 / 趋势 / 排行」这类业务词。
     * 剔完剩余长度不足 2 字时视为「这条需求没有可检索内容」，返回空 —— 这才是正确行为：
     * 闲聊 / 问答类请求本来就不该拿页面当范例。
     * <p>
     * 这是语料很少时的必要补丁；语料变多后 IDF 会自然压低通用词的权重，
     * 到那时可以把这份名单收窄。
     */
    private static final List<String> GENERIC_TERMS = List.of(
            "一个", "一些", "哪些", "什么", "怎么", "如何", "帮我", "请", "麻烦",
            "需要", "可以", "想要", "我要", "给我", "生成", "做",
            "系统", "页面", "组件", "功能", "模块", "东西", "内容"
    );

    /**
     * 剔除通用词后返回可检索的核心需求；没有实质内容时返回 null。
     */
    private static String coreKeyword(String keyword) {
        String core = keyword;
        for (String term : GENERIC_TERMS) {
            core = core.replace(term, " ");
        }
        core = core.replaceAll("[\\s，。、；：！？,.;:!?\"'（）()\\[\\]]+", "");
        return core.length() < 2 ? null : core;
    }

    private List<RqPageIndex> selectIndexes(String keyword, Long moduleId, int limit) {
        if (StringUtils.hasText(keyword)) {
            String core = coreKeyword(keyword);
            if (core == null) {
                log.debug("参考页面：需求剔除通用词后无可检索内容，本次不给示例。keyword={}", keyword);
                return List.of();
            }
            double minRatio = properties.getReference().getMinRatio();
            try {
                List<RqPageIndex> matched = pageIndexMapper.searchByFulltext(
                        core, moduleId, limit, minRatio);
                if (matched != null && !matched.isEmpty()) {
                    return matched;
                }
                log.debug("参考页面：全文检索零命中，本次不给示例。moduleId={}, core={}",
                        moduleId, core);
            } catch (RuntimeException e) {
                // 全文索引不可用（如建表脚本未执行）时降级为「无示例」，不阻断生成
                log.warn("参考页面全文检索失败，本次不给示例: {}", e.getMessage());
            }
            return List.of();
        }
        LambdaQueryWrapper<RqPageIndex> wrapper = new LambdaQueryWrapper<RqPageIndex>()
                .eq(moduleId != null, RqPageIndex::getModuleId, moduleId)
                .orderByDesc(RqPageIndex::getLastIndexedAt)
                .last("LIMIT " + limit);
        return pageIndexMapper.selectList(wrapper);
    }

    private PageLogicDoc loadLogic(RqPageIndex index) {
        try {
            Query query = new Query(Criteria.where("pageId").is(index.getPageId()));
            if (StringUtils.hasText(index.getSchemaHash())) {
                query.addCriteria(Criteria.where("schemaHash").is(index.getSchemaHash()));
            }
            // 语义化版本号不能按字符串排序；同一 schemaHash 下取最近抽取的一份
            query.with(Sort.by(Sort.Direction.DESC, "extractedAt")).limit(1);
            return mongoTemplate.findOne(query, PageLogicDoc.class);
        } catch (RuntimeException e) {
            log.debug("页面逻辑快照读取失败: pageId={}, error={}", index.getPageId(), e.getMessage());
            return null;
        }
    }

    private PageReferenceVO toVO(RqPageIndex index, PageLogicDoc logic) {
        PageReferenceVO vo = new PageReferenceVO();
        vo.setPageId(index.getPageId());
        vo.setPageName(firstNonBlank(index.getPageName(), logic.getSummary()));
        vo.setVersion(logic.getVersion());
        vo.setSchemaHash(logic.getSchemaHash());
        vo.setSummary(logic.getSummary());
        vo.setApis(sanitizeApis(logic.getApis()));
        vo.setDicts(sanitizeDicts(logic.getDicts()));
        vo.setVariables(sanitizeVariables(logic.getVariables()));
        vo.setElements(sanitizeElements(logic.getElements()));
        vo.setBindings(sanitizeBindings(logic.getBindings()));
        return vo;
    }

    // ---------------------------------------------------------------- API

    private List<Map<String, Object>> sanitizeApis(Map<String, Object> apis) {
        if (apis == null || apis.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Object> entry : apis.entrySet()) {
            if (result.size() >= MAX_APIS) {
                break;
            }
            Map<String, Object> raw = asMap(entry.getValue());
            if (raw == null) {
                continue;
            }
            Map<String, Object> api = new LinkedHashMap<>();
            put(api, "id", firstNonBlank(text(raw.get("id")), entry.getKey()));
            put(api, "code", text(raw.get("code")));
            put(api, "name", text(raw.get("name")));
            put(api, "method", text(raw.get("method")));
            put(api, "url", stripQuery(text(raw.get("url"))));
            put(api, "sourceType", text(raw.get("sourceType")));

            Map<String, Object> source = asMap(raw.get("source"));
            boolean global = source != null && "reference".equals(String.valueOf(source.get("mode")));
            api.put("scope", global ? "global" : "page");
            if (global) {
                put(api, "dataSourceCode", text(raw.get("code")));
            }
            List<String> requestFields = new ArrayList<>(extractKeys(raw.get("params")));
            for (String key : extractKeys(raw.get("body"))) {
                if (!requestFields.contains(key)) {
                    requestFields.add(key);
                }
            }
            if (!requestFields.isEmpty()) {
                api.put("requestFields", requestFields.subList(0, Math.min(MAX_FIELDS, requestFields.size())));
            }
            Map<String, Object> resultMapping = sanitizeResult(raw.get("result"));
            if (resultMapping != null) {
                api.put("result", resultMapping);
            }
            api.put("authRequired", nonEmpty(raw.get("headers")) || nonEmpty(raw.get("interceptors")));
            if (raw.get("autoLoad") instanceof Boolean autoLoad) {
                api.put("autoLoad", autoLoad);
            }
            Map<String, Object> requestArgs = sanitizeRequestArgs(raw.get("requestArgs"));
            if (requestArgs != null && !requestArgs.isEmpty()) {
                api.put("requestArgs", requestArgs);
            }
            List<Map<String, Object>> variableWrites = sanitizeVariableWrites(raw.get("variableWrites"));
            if (!variableWrites.isEmpty()) {
                api.put("variableWrites", variableWrites);
            }
            result.add(api);
        }
        return result;
    }

    private Map<String, Object> sanitizeResult(Object value) {
        Map<String, Object> raw = asMap(value);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : List.of("code", "codeValue", "data", "msg")) {
            Object item = raw.get(key);
            if (item != null && isScalar(item)) {
                result.put(key, item);
            }
        }
        return result.isEmpty() ? null : result;
    }

    // ---------------------------------------------------------------- 字典 / 变量

    private List<Map<String, Object>> sanitizeDicts(Object rawDicts) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : entries(rawDicts).entrySet()) {
            if (result.size() >= MAX_DICTS) {
                break;
            }
            Map<String, Object> raw = entry.getValue();
            Map<String, Object> dict = new LinkedHashMap<>();
            put(dict, "dictType", firstNonBlank(text(raw.get("dictType")), entry.getKey()));
            put(dict, "name", firstNonBlank(text(raw.get("dictTypeName")), text(raw.get("name"))));
            put(dict, "description", text(raw.get("description")));
            Map<String, Object> source = asMap(raw.get("source"));
            if (source != null) {
                put(dict, "moduleCode", text(source.get("moduleCode")));
            }
            result.add(dict);
        }
        return result;
    }

    private List<Map<String, Object>> sanitizeVariables(Object rawVariables) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : entries(rawVariables).entrySet()) {
            if (result.size() >= MAX_VARIABLES) {
                break;
            }
            Map<String, Object> raw = entry.getValue();
            Map<String, Object> variable = new LinkedHashMap<>();
            put(variable, "name", firstNonBlank(text(raw.get("name")), text(raw.get("code")), entry.getKey()));
            put(variable, "type", text(raw.get("type")));
            put(variable, "description", text(raw.get("description")));
            Map<String, Object> fields = asMap(raw.get("defaultValue"));
            if (fields != null && !fields.isEmpty()) {
                variable.put("fields", new ArrayList<>(fields.keySet()));
            }
            result.add(variable);
        }
        return result;
    }

    // ---------------------------------------------------------------- 元素 / 绑定

    private List<Map<String, Object>> sanitizeElements(List<Map<String, Object>> elements) {
        if (elements == null || elements.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> raw : elements) {
            if (result.size() >= MAX_ELEMENTS) {
                break;
            }
            Map<String, Object> element = new LinkedHashMap<>();
            put(element, "id", text(raw.get("id")));
            put(element, "type", text(raw.get("type")));
            put(element, "parentId", text(raw.get("parentId")));
            Map<String, Object> api = sanitizeElementApi(raw.get("apiBinding") != null
                    ? raw.get("apiBinding") : raw.get("api"));
            if (api != null) {
                element.put("api", api);
            }
            Map<String, Object> props = asMap(deepSanitize(raw.get("props"), 0));
            if (props != null && !props.isEmpty()) {
                element.put("props", props);
            }
            result.add(element);
        }
        return result;
    }

    private Map<String, Object> sanitizeElementApi(Object value) {
        Map<String, Object> raw = asMap(value);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Map<String, Object> api = new LinkedHashMap<>();
        put(api, "apiId", text(raw.get("apiId")));
        put(api, "sourceField", text(raw.get("sourceField")));
        put(api, "dictType", text(raw.get("dictType")));
        Object transforms = deepSanitize(raw.get("transforms"), 0);
        if (transforms != null) {
            api.put("transforms", transforms);
        }
        return api.isEmpty() ? null : api;
    }

    private List<Map<String, Object>> sanitizeBindings(List<Map<String, Object>> bindings) {
        if (bindings == null || bindings.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> raw : bindings) {
            if (result.size() >= MAX_BINDINGS) {
                break;
            }
            Map<String, Object> binding = new LinkedHashMap<>();
            put(binding, "elementId", text(raw.get("elementId")));
            put(binding, "type", text(raw.get("type")));
            Object rawApi = raw.get("api");
            Map<String, Object> apiMap = asMap(rawApi);
            put(binding, "apiId", apiMap != null
                    ? text(apiMap.get("apiId")) : text(rawApi));
            put(binding, "dataSourceCode", text(raw.get("dataSourceCode")));
            putList(binding, "dictTypes", raw.get("dictTypes"));
            putList(binding, "variableCodes", raw.get("variableCodes"));
            result.add(binding);
        }
        return result;
    }

    // ---------------------------------------------------------------- 数据流

    private Map<String, Object> sanitizeRequestArgs(Object value) {
        Map<String, Object> raw = asMap(value);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return asMap(deepSanitize(raw, 0));
    }

    private List<Map<String, Object>> sanitizeVariableWrites(Object value) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (!(value instanceof Collection<?> collection)) {
            return result;
        }
        for (Object item : collection) {
            Map<String, Object> raw = asMap(item);
            if (raw == null) {
                continue;
            }
            Map<String, Object> write = new LinkedHashMap<>();
            put(write, "variable", text(raw.get("variable")));
            put(write, "sourceField", text(raw.get("sourceField")));
            if (!write.isEmpty()) {
                result.add(write);
            }
            if (result.size() >= 10) {
                break;
            }
        }
        return result;
    }

    private Object deepSanitize(Object value, int depth) {
        if (depth > 6) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (isSensitiveKey(key)) {
                    continue;
                }
                Object sanitized = deepSanitize(entry.getValue(), depth + 1);
                if (sanitized != null) {
                    result.put(key, sanitized);
                }
                if (result.size() >= 50) {
                    break;
                }
            }
            return result;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> result = new ArrayList<>();
            for (Object item : collection) {
                Object sanitized = deepSanitize(item, depth + 1);
                if (sanitized != null) {
                    result.add(sanitized);
                }
                if (result.size() >= 50) {
                    break;
                }
            }
            return result;
        }
        if (isScalar(value)) {
            return value;
        }
        return null;
    }

    private boolean isSensitiveKey(String key) {
        String lower = key == null ? "" : key.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("token") || lower.contains("secret") || lower.contains("password")
                || lower.contains("authorization") || lower.contains("cookie")
                || lower.contains("header") || lower.contains("apikey") || lower.contains("api_key");
    }

    // ---------------------------------------------------------------- 工具

    private Map<String, Map<String, Object>> entries(Object raw) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> map = asMap(item);
                if (map == null) {
                    continue;
                }
                String key = firstNonBlank(text(map.get("dictType")), text(map.get("name")),
                        text(map.get("code")), String.valueOf(result.size()));
                result.putIfAbsent(key, map);
            }
        } else if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Map<String, Object> value = asMap(entry.getValue());
                if (value != null) {
                    result.putIfAbsent(String.valueOf(entry.getKey()), value);
                }
            }
        }
        return result;
    }

    private List<String> extractKeys(Object value) {
        Map<String, Object> map = asMap(value);
        if (map == null || map.isEmpty()) {
            return new ArrayList<>();
        }
        return new ArrayList<>(map.keySet());
    }

    private boolean nonEmpty(Object value) {
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        if (value instanceof Collection<?> collection) {
            return !collection.isEmpty();
        }
        return value != null;
    }

    private boolean isScalar(Object value) {
        return value instanceof String || value instanceof Number || value instanceof Boolean;
    }

    private String stripQuery(String url) {
        if (!StringUtils.hasText(url)) {
            return null;
        }
        int query = url.indexOf('?');
        int fragment = url.indexOf('#');
        int end = query < 0 ? fragment : (fragment < 0 ? query : Math.min(query, fragment));
        return end < 0 ? url : url.substring(0, end);
    }

    private Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    private String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private void put(Map<String, Object> target, String key, String value) {
        if (StringUtils.hasText(value)) {
            target.put(key, value);
        }
    }

    private void putList(Map<String, Object> target, String key, Object value) {
        if (value instanceof Collection<?> collection && !collection.isEmpty()) {
            target.put(key, new ArrayList<>(collection));
        }
    }
}

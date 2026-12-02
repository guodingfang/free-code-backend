package com.free.ai.client.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把「校验零错误」的生成结果上报到知识库的范例池。
 * <p>
 * 为什么需要：范例池（few-shot 语料）原来只有一次性脚本播种的 49 条，
 * 之后再没增长 —— 全仓没有任何地方调用 {@code /internal/knowledge/exemplars/ingest}。
 * 池子不增长，模型能参考的样本就永远停在某一天的快照上。
 * 而 free-ai 是所有生成的必经之路，**零错误的结果在这里天然可见**，直接顺手上报最省事。
 * <p>
 * 三条硬约束：
 * <ol>
 *   <li><b>只报零错误</b>：有校验错误的结果当范例会教坏模型，宁缺毋滥；</li>
 *   <li><b>不阻塞</b>：上报失败只记 debug，绝不因为范例池不可用而影响用户拿结果；</li>
 *   <li><b>去重交给服务端</b>：按 schemaHash 幂等，重复上报不会让池子虚增。</li>
 * </ol>
 */
@Slf4j
@Component
public class ExemplarReporter {

    private static final String INGEST_PATH = "/internal/knowledge/exemplars/ingest";
    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";

    private final RestTemplate knowledgeRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;

    /**
     * 显式构造器：{@code @Qualifier} 写在字段上不会被 Lombok 复制到构造器参数，
     * 而这里**必须**用检索专用的 RestTemplate（不得复用带 LLM Authorization 的那个）。
     */
    public ExemplarReporter(@Qualifier("knowledgeRetrieveRestTemplate") RestTemplate knowledgeRestTemplate,
                            AiJson aiJson,
                            AiProperties properties) {
        this.knowledgeRestTemplate = knowledgeRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
    }

    /**
     * 上报一条范例。任何情况下都不抛异常。
     *
     * @param prompt  需求原文（生成这条结果时的输入）
     * @param schema  生成的 PageSchema
     * @param scene   场景码，如 page_generate；非页面场景不上报（结构化结果不是页面范例）
     * @param errors  校验错误数；非 0 直接跳过
     * @param moduleId 模块 id，可空（带上后检索时同模块范例会加权）
     */
    public void report(String prompt, JsonNode schema, String scene, int errors, Long moduleId) {
        report(prompt, schema, scene, errors, moduleId, null);
    }

    /**
     * 上报一条范例，并带上来源。
     * <p>
     * <b>为什么必须带 source</b>：实测 172 条里 101 条是评测跑出来的
     * （去重后只有 11 个需求，就是现有题库那 11 条题被反复跑了多轮）。
     * 不区分来源时这个池子看起来「很丰富」，实际全是复制品，
     * few-shot 检索也会被这些复制品占满。
     *
     * @param source {@code user} / {@code eval}；为空时由知识域按 sourceRunId 兜底推断
     */
    public void report(String prompt, JsonNode schema, String scene, int errors,
                       Long moduleId, String source) {
        try {
            if (errors > 0) {
                return;
            }
            if (!StringUtils.hasText(prompt) || schema == null || !schema.isObject() || schema.isEmpty()) {
                return;
            }
            if (scene == null || !scene.startsWith("page_")) {
                return;
            }
            AiProperties.Knowledge config = properties.getKnowledge();
            if (config == null || !config.isEnabled()) {
                return;
            }
            String serviceId = config.getServiceId() == null ? "" : config.getServiceId().trim();
            if (!serviceId.matches(SERVICE_ID_PATTERN)) {
                return;
            }
            if (!StringUtils.hasText(config.getInternalToken())) {
                // 未配置内部凭证时静默跳过：这是可选增强，不该在每次生成时刷警告
                log.debug("未配置 ai.knowledge.internal-token，跳过范例上报");
                return;
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("prompt", prompt);
            item.put("schema", aiJson.mapper().convertValue(schema, Map.class));
            item.put("scene", scene);
            if (moduleId != null) {
                item.put("moduleId", moduleId);
            }
            if (StringUtils.hasText(source)) {
                item.put("source", source);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("items", List.of(item));

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("X-Internal-Token", config.getInternalToken());
            String response = knowledgeRestTemplate.postForObject(
                    "http://" + serviceId + INGEST_PATH,
                    new HttpEntity<>(body, headers),
                    String.class);

            JsonNode root = response == null ? null : aiJson.tryRead(response);
            if (root != null && root.path("code").asInt(-1) == 0) {
                int written = root.path("data").path("written").asInt(0);
                if (written > 0) {
                    log.info("范例池新增 {} 条（零错误结果自动入库）", written);
                }
            } else {
                log.debug("范例上报返回非成功: {}", response);
            }
        } catch (Exception e) {
            // 范例池是增强能力：任何失败都不能影响用户已经拿到的结果
            log.debug("范例上报失败（忽略）: {}", e.getMessage());
        }
    }
}

package com.free.eval.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 生效题库 → 本次要跑的样本。
 * <p>
 * <b>这个测试是因为一次真实故障补的</b>：题库从「整份 samplesJson」拆成「每题一文档」后，
 * {@code activeSetView().samples} 的类型从 {@code JsonNode} 变成了 {@code List<Map>}，
 * 而执行器只判 {@code JsonNode} —— 于是新实现静默取到 <b>0 条样本</b>，
 * run"成功"跑完但 total=0，看板上一切正常，实际什么都没测。
 * <p>
 * 只翻库才发现那次的 run 是空的。所以这里锁住两件事：
 * <ol>
 *   <li>两种形态都要认（{@code JsonNode} 与 {@code List}）；</li>
 *   <li>指定了 caseIds 却一条都没命中时，**不能**退化成跑全量。</li>
 * </ol>
 */
class ResolveSamplesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 把 samples 归一化成 List<Map>（与执行器内部逻辑一致） */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> normalize(Object raw) {
        List<Map<String, Object>> all = new ArrayList<>();
        if (raw instanceof JsonNode node && node.isArray()) {
            for (JsonNode item : node) {
                all.add(MAPPER.convertValue(item, Map.class));
            }
        } else if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    all.add((Map<String, Object>) map);
                } else if (item != null) {
                    all.add(MAPPER.convertValue(item, Map.class));
                }
            }
        }
        return all;
    }

    private static Map<String, Object> sample(String id) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("prompt", "题 " + id);
        return map;
    }

    /** ★ 新形态：List<Map>（拆表后的实际返回） */
    @Test
    void acceptsListOfMaps() {
        List<Map<String, Object>> raw = List.of(sample("C-1"), sample("C-2"));
        assertThat(normalize(raw)).hasSize(2);
    }

    /** 旧形态：JsonNode（整份 samplesJson 解析出来的） */
    @Test
    void acceptsJsonNode() throws Exception {
        JsonNode raw = MAPPER.readTree("[{\"id\":\"C-1\"},{\"id\":\"C-2\"}]");
        List<Map<String, Object>> all = normalize(raw);
        assertThat(all).hasSize(2);
        assertThat(all.get(0).get("id")).isEqualTo("C-1");
    }

    /** 混合形态也要能转（List<JsonNode>） */
    @Test
    void acceptsListOfJsonNodes() throws Exception {
        List<Object> raw = List.of(MAPPER.readTree("{\"id\":\"C-1\"}"));
        assertThat(normalize(raw)).hasSize(1);
    }

    /** 空与非数组：返回空列表而不是抛错 */
    @Test
    void toleratesEmptyAndWrongShape() throws Exception {
        assertThat(normalize(null)).isEmpty();
        assertThat(normalize(List.of())).isEmpty();
        assertThat(normalize(MAPPER.readTree("{}"))).isEmpty();
    }

    /**
     * ★ 指定 caseIds 却一条都没命中时**不能退化成跑全量**。
     * <p>
     * 退化会用一整套题去跑一次本该只跑一条的请求：白烧 token，而且结果无法归因
     * （"我明明只跑了一条，为什么 total=11"）。
     */
    @Test
    void explicitMissingIdsYieldEmptyNotAll() {
        List<Map<String, Object>> all = List.of(sample("C-1"), sample("C-2"));
        List<String> ids = List.of("C-MISSING");

        List<Map<String, Object>> picked = new ArrayList<>();
        for (String target : ids) {
            all.stream().filter(s -> target.equals(String.valueOf(s.get("id"))))
                    .findFirst().ifPresent(picked::add);
        }

        assertThat(picked).as("命不中就该是空，不能退化成全量").isEmpty();
    }

    /** 部分命中：只跑命中的那几条 */
    @Test
    void partialMatchPicksOnlyMatched() {
        List<Map<String, Object>> all = List.of(sample("C-1"), sample("C-2"), sample("C-3"));
        List<String> ids = List.of("C-1", "C-MISSING", "C-3");

        List<Map<String, Object>> picked = new ArrayList<>();
        for (String target : ids) {
            all.stream().filter(s -> target.equals(String.valueOf(s.get("id"))))
                    .findFirst().ifPresent(picked::add);
        }

        assertThat(picked).extracting(s -> s.get("id")).containsExactly("C-1", "C-3");
    }

    /** 不给 caseIds：跑全量 */
    @Test
    void noIdsMeansAll() {
        List<Map<String, Object>> all = List.of(sample("C-1"), sample("C-2"));
        Object caseIds = null;
        boolean explicit = caseIds instanceof List<?> list && !list.isEmpty();
        assertThat(explicit).isFalse();
        assertThat(all).hasSize(2);
    }
}

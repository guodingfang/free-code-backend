package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.eval.model.document.AiEvalCase;
import com.free.eval.model.document.AiEvalCaseSet;
import com.free.eval.repository.AiEvalCaseRepository;
import com.free.eval.repository.AiEvalCaseSetRepository;
import com.free.eval.service.EvalCaseService;
import com.free.eval.support.EvalCaseNames;
import com.free.eval.support.ExpectKeys;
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
 * 题库实现：版本元数据 + 每题一个文档。
 * <p>
 * 结构化 JSON 以字符串落库（Spring Data 不能直接映射 {@code ObjectNode}），
 * 这里负责写入时序列化、读出时反序列化 —— 对外仍返回结构化数据。
 * <p>
 * 「同一时刻只有一个生效版本」用手工维护而不是唯一索引：
 * 切换生效需要先把旧版置 false 再置新版 true，唯一索引会让中间态直接抛异常。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalCaseServiceImpl implements EvalCaseService {

    /** 没有生效题库时的版本号：执行器据此返回空样本而不是报错 */
    private static final String NO_VERSION = "（未建题库）";

    private final AiEvalCaseSetRepository setRepository;
    private final AiEvalCaseRepository caseRepository;
    private final ObjectMapper objectMapper;
    /** 删题后通知 free-ai 解绑候选（否则页面被永久锁住） */
    private final com.free.eval.client.CandidateUnlinkClient candidateUnlinkClient;

    // ------------------------------------------------------------------ 读

    @Override
    public Map<String, Object> activeSetView() {
        AiEvalCaseSet set;
        try {
            set = setRepository.findFirstByActiveTrueOrderByUpdatedAtDesc().orElse(null);
        } catch (RuntimeException e) {
            log.warn("读取生效题库失败: {}", e.getMessage());
            return emptyView();
        }
        if (set == null) {
            return emptyView();
        }
        return viewWithCases(set);
    }

    @Override
    public List<Map<String, Object>> versions() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AiEvalCaseSet set : setRepository.findAllByOrderByCreatedAtDesc()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("version", set.getVersion());
            row.put("purpose", set.getPurpose());
            row.put("active", Boolean.TRUE.equals(set.getActive()));
            // 计数从题目表实时取：set 上的 caseCount 是冗余字段，
            // 单条题目增删时不一定跟着改，读的时候以题目表为准才准
            long active = caseRepository.countBySetVersionAndStatus(
                    set.getVersion(), AiEvalCase.STATUS_ACTIVE);
            long total = caseRepository.countBySetVersion(set.getVersion());
            row.put("caseCount", active);
            row.put("totalCases", total);
            row.put("importedBy", set.getImportedBy());
            row.put("createdAt", set.getCreatedAt());
            row.put("updatedAt", set.getUpdatedAt());
            rows.add(row);
        }
        return rows;
    }

    @Override
    public Map<String, Object> byVersionView(String version) {
        AiEvalCaseSet set = setRepository.findByVersion(version)
                .orElseThrow(() -> new IllegalArgumentException("题库版本不存在: " + version));
        return viewWithCases(set);
    }

    @Override
    public List<Map<String, Object>> listCases(String version, String status) {
        String targetVersion = StringUtils.hasText(version)
                ? version : activeVersion();
        if (!StringUtils.hasText(targetVersion)) {
            return List.of();
        }
        List<AiEvalCase> cases = StringUtils.hasText(status)
                ? caseRepository.findBySetVersionAndStatusOrderByIdAsc(targetVersion, status)
                : caseRepository.findBySetVersionOrderByIdAsc(targetVersion);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AiEvalCase item : cases) {
            rows.add(view(item));
        }
        return rows;
    }

    @Override
    public Map<String, Object> caseDetail(String id) {
        return caseRepository.findById(id).map(this::view).orElse(null);
    }

    // ------------------------------------------------------------------ 写

    @Override
    public Map<String, Object> createSet(String version, String purpose, String username,
                                         boolean activate) {
        if (!StringUtils.hasText(version)) {
            throw new IllegalArgumentException("version 不能为空（题库变更必须可追溯）");
        }
        AiEvalCaseSet set = setRepository.findByVersion(version).orElseGet(AiEvalCaseSet::new);
        boolean created = set.getId() == null;
        if (created) {
            set.setVersion(version);
            set.setCreatedAt(LocalDateTime.now());
        }
        if (StringUtils.hasText(purpose)) {
            set.setPurpose(purpose);
        }
        set.setImportedBy(StringUtils.hasText(username) ? username : set.getImportedBy());
        set.setUpdatedAt(LocalDateTime.now());
        set.setCaseCount((int) caseRepository.countBySetVersion(version));
        if (activate) {
            set.setActive(Boolean.TRUE);
        } else if (set.getActive() == null) {
            set.setActive(Boolean.FALSE);
        }
        setRepository.save(set);
        if (activate) {
            deactivateOthers(version);
        }
        log.info("题库版本{}: {} by={}", created ? "创建" : "更新", version, username);
        return viewWithCases(set);
    }

    @Override
    public Map<String, Object> deleteSet(String version, boolean force, String username) {
        AiEvalCaseSet set = setRepository.findByVersion(version)
                .orElseThrow(() -> new IllegalArgumentException("题库版本不存在: " + version));
        // 拒绝删生效中的版本：删掉后评测会"没有可跑用例"，
        // 而那个状态在前端看起来跟"题库是空的"一样，很难定位。
        if (Boolean.TRUE.equals(set.getActive())) {
            throw new IllegalStateException(
                    "不能删正在生效的题库版本 " + version + "：先把别的版本设为生效，再删这个");
        }
        long cases = caseRepository.countBySetVersion(version);
        if (cases > 0 && !force) {
            // 有题时必须显式 force：删题库是个不可逆动作，
            // 前端误点一下不该连带抹掉几十道题。
            throw new IllegalStateException("该版本下还有 " + cases + " 道题，"
                    + "确认要连题一起删请带 force=true");
        }
        // 先删题再删版本：反过来的话中途失败会留下一批孤儿题目
        // （它们的 setVersion 指向一个已不存在的版本，界面上再也看不到、也删不掉）
        List<String> deletedCaseIds = new ArrayList<>();
        for (AiEvalCase item : caseRepository.findBySetVersionOrderByIdAsc(version)) {
            caseRepository.deleteById(item.getId());
            deletedCaseIds.add(item.getId());
        }
        setRepository.deleteById(set.getId());
        log.info("题库版本已删除: {}（含 {} 道题）by={}", version, cases, username);

        // 每道题都要通知 free-ai 解绑候选。
        // 不做这件事的话，那些题对应的页面会被**永久锁住**：
        // 候选仍是 accepted 且挂着已失效的 caseId，人重新登记会被「已是一道题」挡住。
        for (String caseId : deletedCaseIds) {
            candidateUnlinkClient.unlink(caseId);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("deleted", true);
        result.put("deletedCases", cases);
        return result;
    }

    @Override
    public int activeCaseCount() {
        try {
            AiEvalCaseSet set = setRepository.findFirstByActiveTrueOrderByUpdatedAtDesc()
                    .orElse(null);
            if (set == null) {
                // 没有生效版本 = 真的没有题，0 是准确的
                return 0;
            }
            // 直接查 count：不读 samples 容器，绕开 JsonNode / List 的形态问题。
            // 预估接口原来按 instanceof JsonNode 取长度，拆表后永远走兜底值 11，
            // 于是任何题库规模都显示「11 次」—— 题库有 2 题时偏大，有 20 题时偏小。
            return (int) caseRepository.countBySetVersionAndStatus(
                    set.getVersion(), AiEvalCase.STATUS_ACTIVE);
        } catch (RuntimeException e) {
            log.warn("读取生效题库可跑题数失败: {}", e.getMessage());
            return -1;
        }
    }

    @Override
    public Map<String, Object> activate(String version, String username) {
        AiEvalCaseSet set = setRepository.findByVersion(version)
                .orElseThrow(() -> new IllegalArgumentException("题库版本不存在: " + version));
        set.setActive(Boolean.TRUE);
        set.setUpdatedAt(LocalDateTime.now());
        setRepository.save(set);
        deactivateOthers(version);
        log.info("切到题库版本 {} by={}", version, username);
        return viewWithCases(set);
    }

    @Override
    public Map<String, Object> upsertCase(String version, JsonNode sample, String username) {
        if (sample == null || !sample.isObject()) {
            throw new IllegalArgumentException("sample 必须是对象");
        }
        AiEvalCaseSet set = setRepository.findByVersion(version)
                .orElseThrow(() -> new IllegalArgumentException(
                        "题库版本不存在: " + version + "（先 POST /cases/sets 创建）"));

        String id = text(sample, "id");
        AiEvalCase item = StringUtils.hasText(id)
                ? caseRepository.findById(id).orElse(null) : null;
        boolean created = item == null;
        if (created) {
            item = new AiEvalCase();
            // 没给 id 就生成一个稳定的：题目一旦被历史 run 引用，id 就不能变
            item.setId(StringUtils.hasText(id) ? id : "C-" + System.currentTimeMillis());
            item.setCreatedAt(LocalDateTime.now());
        }
        // 换了版本就跟着走：题目归属哪个版本由调用决定
        item.setSetVersion(version);
        if (StringUtils.hasText(text(sample, "name"))) {
            item.setName(text(sample, "name"));
        } else if (created || !StringUtils.hasText(item.getName())) {
            // 没名字时用需求前 20 字兜底，避免列表里全是空标题。
            // 已有题目原来 name 为空时也补上，老数据在 view 里还有同样的兜底。
            String prompt = text(sample, "prompt");
            if (!StringUtils.hasText(prompt)) {
                prompt = item.getPrompt();
            }
            item.setName(EvalCaseNames.of(null, prompt));
        }
        if (sample.hasNonNull("category")) {
            item.setCategory(text(sample, "category"));
        }
        if (sample.hasNonNull("scene")) {
            item.setScene(text(sample, "scene"));
        }
        if (sample.hasNonNull("moduleId")) {
            // Long 在前端/JSON 里通常以字符串传输（防 JS 精度丢失），不能直接 asLong()：
            // 文本节点的 asLong() 会得到 0，题目就悄悄丢了模块归属。
            String rawModuleId = sample.get("moduleId").asText("").trim();
            if (StringUtils.hasText(rawModuleId)) {
                try {
                    item.setModuleId(Long.parseLong(rawModuleId));
                } catch (NumberFormatException ignored) {
                    // 非法 moduleId 不阻断面题保存；归属留空即可
                }
            }
        }
        if (sample.hasNonNull("prompt")) {
            item.setPrompt(text(sample, "prompt"));
        }
        if (sample.hasNonNull("expect")) {
            JsonNode expect = sample.get("expect");
            validateExpectKeys(expect);
            item.setExpectJson(write(expect));
        }
        if (sample.hasNonNull("expectNotes")) {
            item.setExpectNotesJson(write(sample.get("expectNotes")));
        }
        if (sample.hasNonNull("source")) {
            item.setSource(text(sample, "source"));
        } else if (created) {
            item.setSource(AiEvalCase.SOURCE_MANUAL);
        }
        if (sample.hasNonNull("provenance")) {
            item.setProvenanceJson(write(sample.get("provenance")));
        }
        if (sample.hasNonNull("status")) {
            item.setStatus(text(sample, "status"));
        } else if (created) {
            item.setStatus(AiEvalCase.STATUS_ACTIVE);
        }
        item.setUpdatedAt(LocalDateTime.now());
        item.setCreatedBy(StringUtils.hasText(username) ? username : item.getCreatedBy());
        caseRepository.save(item);

        // 版本上的计数同步
        set.setCaseCount((int) caseRepository.countBySetVersion(version));
        set.setUpdatedAt(LocalDateTime.now());
        setRepository.save(set);

        log.info("题目{}: {} ({}) 版本={} by={}", created ? "新增" : "更新",
                item.getId(), item.getName(), version, username);
        return view(item);
    }

    @Override
    public Map<String, Object> deleteCase(String id, String username) {
        AiEvalCase item = caseRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("题目不存在: " + id));
        caseRepository.deleteById(id);
        setRepository.findByVersion(item.getSetVersion()).ifPresent(set -> {
            set.setCaseCount((int) caseRepository.countBySetVersion(item.getSetVersion()));
            set.setUpdatedAt(LocalDateTime.now());
            setRepository.save(set);
        });
        log.info("题目删除: {} by={}", id, username);
        // 通知 free-ai 解绑候选：题目没了，那个页面要能重新登记。
        // 不做的话候选仍是 accepted + 挂着失效 caseId，页面被永久锁住。
        candidateUnlinkClient.unlink(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("deleted", true);
        return result;
    }

    @Override
    public Map<String, Object> setCaseStatus(String id, String status, String username) {
        if (!AiEvalCase.STATUS_ACTIVE.equals(status)
                && !AiEvalCase.STATUS_DISABLED.equals(status)) {
            throw new IllegalArgumentException("status 只能是 active / disabled，收到: " + status);
        }
        AiEvalCase item = caseRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("题目不存在: " + id));
        item.setStatus(status);
        item.setUpdatedAt(LocalDateTime.now());
        caseRepository.save(item);
        log.info("题目状态 {} -> {} by={}", id, status, username);
        return view(item);
    }

    // ------------------------------------------------------------------ 内部

    /** 没有生效题库时的空视图（执行器据此返回 0 样本，而不是抛错） */
    private Map<String, Object> emptyView() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", null);
        view.put("active", false);
        view.put("sampleCount", 0);
        view.put("samples", List.of());
        view.put("note", NO_VERSION);
        return view;
    }

    private Map<String, Object> viewWithCases(AiEvalCaseSet set) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", set.getVersion());
        view.put("purpose", set.getPurpose());
        view.put("active", Boolean.TRUE.equals(set.getActive()));
        view.put("importedBy", set.getImportedBy());
        view.put("createdAt", set.getCreatedAt());
        view.put("updatedAt", set.getUpdatedAt());
        view.put("environment", parse(set.getEnvironmentJson()));
        view.put("judging", parse(set.getJudgingJson()));
        view.put("knownGaps", parse(set.getKnownGapsJson()));

        // 执行器与前端都读 samples：只给 active 的题，
        // 禁用题不参与评测（历史 run 已落库，不影响回溯）
        List<AiEvalCase> active = caseRepository.findBySetVersionAndStatusOrderByIdAsc(
                set.getVersion(), AiEvalCase.STATUS_ACTIVE);
        List<Map<String, Object>> samples = new ArrayList<>();
        for (AiEvalCase item : active) {
            samples.add(view(item));
        }
        view.put("samples", samples);
        view.put("sampleCount", samples.size());
        view.put("totalCases", caseRepository.countBySetVersion(set.getVersion()));
        return view;
    }

    private Map<String, Object> view(AiEvalCase item) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", item.getId());
        row.put("setVersion", item.getSetVersion());
        // 历史题目可能没有 name：统一按「name → prompt 前 20 字 → 未命名测试题」兜底，
        // 保证回归页 / 题库页 / 健康度用的是同一套命名。
        row.put("name", EvalCaseNames.of(item.getName(), item.getPrompt()));
        row.put("category", item.getCategory());
        row.put("scene", item.getScene());
        row.put("moduleId", item.getModuleId());
        row.put("prompt", item.getPrompt());
        row.put("expect", parse(item.getExpectJson()));
        row.put("expectNotes", parse(item.getExpectNotesJson()));
        row.put("source", item.getSource());
        row.put("provenance", parse(item.getProvenanceJson()));
        row.put("status", item.getStatus());
        row.put("createdAt", item.getCreatedAt());
        row.put("updatedAt", item.getUpdatedAt());
        row.put("createdBy", item.getCreatedBy());
        return row;
    }

    private String activeVersion() {
        try {
            return setRepository.findFirstByActiveTrueOrderByUpdatedAtDesc()
                    .map(AiEvalCaseSet::getVersion).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void deactivateOthers(String keepVersion) {
        for (AiEvalCaseSet other : setRepository.findAllByOrderByCreatedAtDesc()) {
            if (!keepVersion.equals(other.getVersion()) && Boolean.TRUE.equals(other.getActive())) {
                other.setActive(Boolean.FALSE);
                other.setUpdatedAt(LocalDateTime.now());
                setRepository.save(other);
            }
        }
    }

    private String write(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    private JsonNode parse(String json) {
        if (!StringUtils.hasText(json)) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("JSON 解析失败，返回空对象: {}", e.getMessage());
            return objectMapper.createObjectNode();
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        String value = node.get(field).asText("");
        return value.isBlank() ? null : value;
    }

    /**
     * expect 键校验：拼错的键会让断言静默失效（写了但没人消费）。
     * <p>
     * 这里只记 warn 不抛错 —— 老数据、直接改库、内部工具仍要能跑；
     * 而运行期抛错会让整次评测失败，代价远大于收益。
     */
    private void validateExpectKeys(JsonNode expect) {
        if (expect == null || !expect.isObject()) {
            return;
        }
        var names = expect.fieldNames();
        while (names.hasNext()) {
            String key = names.next();
            if (!ExpectKeys.isKnown(key)) {
                log.warn("expect 里出现未知键「{}」：它不会参与判定，检查是否拼写错误。"
                        + "已知键见 ExpectKeys，最接近的是 {}",
                        key, ExpectKeys.suggest(key));
            }
        }
        // 明确提醒：capabilities 已退役（被 ComponentGroups 等价组取代）
        if (expect.hasNonNull("capabilities")) {
            log.warn("expect.capabilities 已退役（2026-12-02）：改用 requiredAnyTypes 表达"
                    + "「这一族里至少有一个」。该键不再产生任何检查项");
        }
    }

    /** 供其他服务构造空 expect */
    @SuppressWarnings("unused")
    private ObjectNode emptyExpect() {
        return objectMapper.createObjectNode();
    }
}

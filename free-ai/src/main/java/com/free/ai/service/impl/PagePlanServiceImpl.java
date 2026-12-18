package com.free.ai.service.impl;
import com.free.ai.service.support.ParsedResult;
import com.free.ai.service.PagePlanService;
import com.free.ai.service.ConversationService;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.chat.ChatCompletion;
import com.free.ai.client.chat.ChatMessage;
import com.free.ai.client.chat.ChatProvider;
import com.free.ai.client.chat.ChatRequest;
import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.client.knowledge.KnowledgeClient;
import com.free.ai.client.knowledge.ReferencePageClient;
import com.free.ai.client.chat.MappedError;
import com.free.ai.client.chat.UpstreamErrorMapper;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.model.document.AiPageDraftDoc;
import com.free.ai.model.dto.PagePlanConfirmDTO;
import com.free.ai.model.dto.PagePlanContextDTO;
import com.free.ai.model.dto.PagePlanDTO;
import com.free.ai.model.vo.PagePlanActionVO;
import com.free.ai.model.vo.PagePlanVO;
import com.free.ai.prompt.HistoryBuilder;
import com.free.ai.service.support.PagePlanResourceBuilder;
import com.free.ai.repository.AiPageDraftRepository;
import com.free.ai.scene.PagePlanScene;
import com.free.ai.scene.PagePlanScene.ReplanAnswer;
import com.free.ai.scene.PagePlanScene.ReplanContext;
import com.free.ai.semantic.AssetGateway;
import com.free.ai.support.AiJson;
import com.free.common.security.LessonContext;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Plan：检索引用 → 装配上下文 → 同步调模型 → 校正引用 → 落草稿。
 * <p>
 * 模型输出不合法时返回 1200，不落脏草稿；知识检索不可用只降级为无引用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PagePlanServiceImpl implements PagePlanService {

    private static final String SCENE = "page_plan";
    private static final int DRAFT_TTL_DAYS = 7;
    private static final int MAX_ANSWERS = 20;
    private static final int MAX_ANSWER_CHARS = 2000;
    private static final int MAX_FEEDBACK_CHARS = 4000;
    private static final int MAX_BASE_PLAN_BYTES = 256 * 1024;
    private static final int MAX_RETRIEVE_QUERY_CHARS = 2000;
    /** 引用正文最多保留的字符数：够前端展示 1–2 行即可，避免 Plan 草稿过大。 */
    private static final int CITATION_SNIPPET_MAX = 240;

    private static final String STATUS_DRAFT = "draft";
    private static final String STATUS_CONFIRMED = "confirmed";
    private static final String STATUS_REJECTED = "rejected";
    private static final String STATUS_SUPERSEDED = "superseded";

    private final AiProperties properties;
    private final PagePlanScene planScene;
    private final ChatProvider chatProvider;
    private final ConversationService conversationService;
    private final HistoryBuilder historyBuilder;
    private final KnowledgeClient knowledgeClient;
    private final ComponentCatalogProvider componentCatalogProvider;
    private final ReferencePageClient referencePageClient;
    private final AiPageDraftRepository draftRepository;
    private final AiJson aiJson;
    private final UpstreamErrorMapper errorMapper;
    private final PagePlanResourceBuilder resourceBuilder;
    private final com.free.ai.service.AiImageService aiImageService;
    private final AssetGateway assetGateway;

    public PagePlanVO plan(PagePlanDTO dto, Long userId) {
        ensureConfigured();
        PagePlanContextDTO context = dto.getContext() == null ? new PagePlanContextDTO() : dto.getContext();
        int maxContextBytes = properties.getLimits().getMaxContextBytes();
        if (maxContextBytes > 0 && aiJson.writeBytes(context).length > maxContextBytes) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "上下文超过 " + maxContextBytes + " 字节上限");
        }

        AiPageDraftDoc parent = StringUtils.hasText(dto.getPlanId())
                ? getOwned(dto.getPlanId(), userId) : null;
        // 再规划时前端通常只带 planId/补充信息，模块在上一次规划时已确定；
        // 不继承的话资源/参考页检索会退化成「全局」，规划出的绑定可能来自别的模块。
        if (parent != null && !StringUtils.hasText(context.getModuleId())) {
            context.setModuleId(parent.getModuleId());
        }
        JsonNode previousPlan = null;
        int round = 1;
        List<ReplanAnswer> answers = List.of();
        String effectiveMessage = trimToNull(dto.getMessage());
        String feedback = trimToNull(dto.getFeedback());
        validateFeedback(dto.getFeedback());

        if (parent != null) {
            requireStatus(parent, STATUS_DRAFT, "该规划已确认/已放弃/已被新版替代，不能重新规划");
            previousPlan = resolvePreviousPlan(dto.getBasePlan(), parent);
            round = safeRound(parent.getRound()) + 1;
            String parentMessage = trimToNull(parent.getMessage());
            if (parentMessage != null) {
                // 再规划时 message 视为额外指令，与 feedback 合并；原始需求仍取自上一版
                if (effectiveMessage != null) {
                    feedback = joinText(feedback, effectiveMessage);
                }
                effectiveMessage = parentMessage;
            }
            answers = buildAnswers(dto.getAnswers(), previousPlan);
            boolean hasSupplement = trimToNull(dto.getMessage()) != null
                    || !answers.isEmpty() || feedback != null;
            if (!hasSupplement) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "请至少填写一条补充信息");
            }
        } else if (effectiveMessage == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "message 不能为空");
        }
        if (effectiveMessage == null) {
            effectiveMessage = "请根据补充信息更新上一版规划";
        }
        dto.setMessage(effectiveMessage);
        String retrieveQuery = buildRetrieveQuery(effectiveMessage, answers, feedback);

        List<ChatMessage> history = loadHistory(dto.getConversationId(), userId);
        List<String> warnings = new ArrayList<>();

        JsonNode filters = resourceBuilder.filters(context);
        KnowledgeClient.RetrieveResult retrieved = knowledgeClient.retrieve(retrieveQuery, filters);
        if (!retrieved.available()) {
            warnings.add("知识检索不可用（" + retrieved.message() + "），本次规划不含文档引用");
        } else if (retrieved.chunks() == null || retrieved.chunks().isEmpty()) {
            // pageId 过滤只命中「已关联到该页面」的文档。页面没有关联文档时会被过滤成 0 条，
            // 模型只能靠资源清单猜字段名，所以这里退回全库检索并明确告知用户。
            if (hasPageFilter(filters)) {
                KnowledgeClient.RetrieveResult relaxed =
                        knowledgeClient.retrieve(retrieveQuery, withoutPageFilter(filters));
                if (relaxed.available() && relaxed.chunks() != null && !relaxed.chunks().isEmpty()) {
                    warnings.add("该页面未关联知识文档，已改用全库检索补充引用");
                    retrieved = relaxed;
                }
            }
            if (retrieved.chunks() == null || retrieved.chunks().isEmpty()) {
                warnings.add("未检索到相关知识文档，本次规划仅依据资源清单，字段名需人工核对");
            }
        }
        JsonNode knowledgePayload = resourceBuilder.knowledge(retrieved);

        JsonNode catalog = context.getComponentCatalog();
        if (catalog == null || catalog.isNull() || catalog.isEmpty()) {
            catalog = componentCatalogProvider.fetchCatalog();
        }
        if (catalog == null || catalog.isNull() || catalog.isEmpty()) {
            warnings.add("组件目录不可用，规划中的组件类型未经真实目录确认");
        }
        JsonNode resources = resourceBuilder.resources(retrieveQuery, context.getModuleId(), warnings);
        if (resources.isEmpty()) {
            warnings.add("资源清单不可用，规划中的数据源/字典/变量绑定未经确认");
        }
        JsonNode referencePages = referencePageClient.fetch(retrieveQuery,
                parseLongOrNull(context.getModuleId()), 3);

        ReplanContext replan = parent == null ? null
                : new ReplanContext(parent.getId(), round, previousPlan, answers, feedback);
        List<ChatMessage> messages = planScene.buildMessages(dto, history, knowledgePayload,
                catalog, resources, referencePages, replan);
        // 规划阶段的规则注入。
        // <b>为什么必须在 plan 阶段注入</b>：Agent 的 create 流程是 plan → confirm → generate，
        // 组件组合与 dataBindings 在 plan 这一步就定死了，而且 plan 会被序列化进 generate 的
        // context.plan。只在 generate 阶段注入，等于让模型去和"自己刚刚确认过的方案"较劲 ——
        // 「排行要用 TablePro」这类规则在 generate 阶段说已经来不及了。
        // <p>
        // 注入内容由 {@code AssetGateway} 统一编排（变体 + 规则），所以变体也自动覆盖到规划层；
        // 范例不注入规划（它给的是"页面长什么样"，规划阶段还没有元素）。
        List<String> lessonIds = List.of();
        List<String> variantIds = List.of();
        if (LessonContext.enabled()) {
            AssetGateway.Bundle assets = assetGateway.assemble(
                    AiQualityItem.LAYER_PLAN, planScene.code(), effectiveMessage, null,
                    parseLongOrNull(context.getModuleId()));
            if (!assets.isEmpty()) {
                messages = appendToLastUser(messages, assets.block());
                lessonIds = assets.itemIds();
                variantIds = assets.variantIds();
                log.info("规划注入 {} 条规则 / {} 条变体，{} 字符",
                        lessonIds.size(), variantIds.size(), assets.chars());
            }
        }
        // 参考图：把最后一条 user 消息换成多模态（imageIds 为空时原样返回）
        messages = aiImageService.decorate(messages, dto.getImageIds(), userId);
        AiProperties.SceneOptions options = sceneOptions();
        ChatRequest request = ChatRequest.builder()
                .model(modelOf(options))
                .messages(messages)
                .temperature(options.getTemperature())
                .maxTokens(options.getMaxTokens())
                .jsonMode(options.isJsonMode())
                .build();

        ChatCompletion completion;
        try {
            completion = chatProvider.complete(request);
        } catch (Exception e) {
            MappedError mapped = errorMapper.map(e);
            log.warn("Plan 生成失败 conversationId={}, code={}, error={}",
                    dto.getConversationId(), mapped.code(), e.getClass().getSimpleName());
            throw new BusinessException(mapped.code(), mapped.message());
        }

        ParsedResult parsed = planScene.parse(completion.getContent(),
                properties.getLimits().getMaxSchemaBytes());
        if (!parsed.isParseOk() || parsed.getSchema() == null || !parsed.getSchema().isObject()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "模型返回的规划不是合法 JSON，请重试");
        }
        if (parsed.getWarnings() != null) {
            warnings.addAll(parsed.getWarnings());
        }
        ObjectNode plan = ((ObjectNode) parsed.getSchema()).deepCopy();
        if (!normalizePlan(plan, warnings)) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "模型返回的规划缺少 sections，请重试");
        }
        correctCitations(plan, retrieved, warnings);

        AiPageDraftDoc draft = saveDraft(dto, context, userId, plan, parent, round,
                previousPlan, answers, feedback);
        supersedeParent(parent, draft, userId);

        return PagePlanVO.builder()
                .planId(draft.getId())
                .parentPlanId(draft.getParentPlanId())
                .round(draft.getRound())
                .conversationId(draft.getConversationId())
                .summary(text(plan, "summary"))
                .sections(plan.get("sections"))
                .citations(plan.get("citations"))
                .risks(plan.get("risks"))
                .openQuestions(plan.get("openQuestions"))
                .confidence(text(plan, "confidence"))
                .plan(plan)
                .warnings(warnings)
                .mode(retrieved.mode())
                .vectorUsed(retrieved.vectorUsed())
                .fallback(retrieved.fallback())
                .lessonIds(lessonIds)
                .variantIds(variantIds)
                .build();
    }

    /**
     * 把注入块追加到最后一条 user 消息的末尾。
     * <p>
     * 为什么不新起一条 user 消息：连续两条 user 消息在部分上游会被合并或截断，
     * 而且"系统说明"夹在两条用户发言之间会让模型误以为那是用户新提的要求。
     * 追加在同一段末尾、紧贴输出，服从度最高。
     */
    private static List<ChatMessage> appendToLastUser(List<ChatMessage> messages, String block) {
        if (messages == null || messages.isEmpty() || block == null || block.isBlank()) {
            return messages;
        }
        int lastUser = -1;
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("user".equals(messages.get(i).getRole())) {
                lastUser = i;
                break;
            }
        }
        if (lastUser < 0) {
            return messages;
        }
        ChatMessage original = messages.get(lastUser);
        // 多模态消息不能简单拼字符串（content 是数组），只处理纯文本形态；
        // 有图时跳过注入 —— 宁可少一次注入，也不能把图片部分弄丢。
        if (original.hasImages()) {
            return messages;
        }
        List<ChatMessage> copy = new ArrayList<>(messages);
        copy.set(lastUser, ChatMessage.user(
                (original.text() == null ? "" : original.text()) + "\n\n" + block));
        return copy;
    }

    public PagePlanActionVO confirm(PagePlanConfirmDTO dto, Long userId) {
        AiPageDraftDoc draft = getOwned(dto.getPlanId(), userId);
        JsonNode plan = dto.getPlan();
        if (plan == null || !plan.isObject()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "plan 必须是 JSON 对象");
        }
        long updated = draftRepository.updateStatusAndPlan(draft.getId(), String.valueOf(userId),
                STATUS_DRAFT, STATUS_CONFIRMED, aiJson.write(plan), LocalDateTime.now());
        if (updated == 0) {
            AiPageDraftDoc current = getOwned(draft.getId(), userId);
            if (STATUS_CONFIRMED.equals(current.getStatus())) {
                return new PagePlanActionVO(current.getId(), STATUS_CONFIRMED);
            }
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "该规划已放弃/已被新版替代，不能确认");
        }
        return new PagePlanActionVO(draft.getId(), STATUS_CONFIRMED);
    }

    public PagePlanActionVO reject(String planId, Long userId) {
        AiPageDraftDoc draft = getOwned(planId, userId);
        long updated = draftRepository.updateStatus(draft.getId(), String.valueOf(userId),
                STATUS_DRAFT, STATUS_REJECTED, LocalDateTime.now());
        if (updated == 0) {
            AiPageDraftDoc current = getOwned(draft.getId(), userId);
            if (STATUS_REJECTED.equals(current.getStatus())) {
                return new PagePlanActionVO(current.getId(), STATUS_REJECTED);
            }
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "该规划已确认/已被新版替代，不能放弃");
        }
        return new PagePlanActionVO(draft.getId(), STATUS_REJECTED);
    }

    /**
     * 生成接口使用：按 userId 隔离读取草稿；查不到返回 1100。
     */
    public AiPageDraftDoc getOwned(String planId, Long userId) {
        if (!StringUtils.hasText(planId)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "planId 不能为空");
        }
        return draftRepository.findByIdAndUserId(planId, String.valueOf(userId))
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "规划草稿不存在"));
    }

    private AiPageDraftDoc saveDraft(PagePlanDTO dto, PagePlanContextDTO context, Long userId,
                                     ObjectNode plan, AiPageDraftDoc parent, int round,
                                     JsonNode basePlan, List<ReplanAnswer> answers, String feedback) {
        LocalDateTime now = LocalDateTime.now();
        AiPageDraftDoc draft = new AiPageDraftDoc();
        draft.setId(new ObjectId().toHexString());
        draft.setUserId(String.valueOf(userId));
        draft.setConversationId(dto.getConversationId());
        draft.setPageId(context.getPageId());
        draft.setModuleId(context.getModuleId());
        draft.setMessage(dto.getMessage());
        draft.setPlanJson(aiJson.write(plan));
        draft.setParentPlanId(parent == null ? null : parent.getId());
        draft.setRound(round);
        draft.setAnswersJson(answers == null || answers.isEmpty() ? null : aiJson.write(answers));
        draft.setFeedback(feedback);
        draft.setBasePlanJson(basePlan == null || basePlan.isNull() ? null : aiJson.write(basePlan));
        draft.setStatus(STATUS_DRAFT);
        draft.setCreatedAt(now);
        draft.setUpdatedAt(now);
        draft.setExpiresAt(now.plusDays(DRAFT_TTL_DAYS));
        try {
            return draftRepository.save(draft);
        } catch (Exception e) {
            log.warn("保存 Plan 草稿失败 userId={}: {}", userId, e.getMessage());
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "规划草稿保存失败，请重试");
        }
    }

    /**
     * 新草稿保存成功后，把上一版置为 superseded；并发失败时删除新草稿，保证只有一条有效 Plan。
     */
    private void supersedeParent(AiPageDraftDoc parent, AiPageDraftDoc draft, Long userId) {
        if (parent == null) {
            return;
        }
        long updated = draftRepository.updateStatus(parent.getId(), String.valueOf(userId),
                STATUS_DRAFT, STATUS_SUPERSEDED, LocalDateTime.now());
        if (updated > 0) {
            return;
        }
        try {
            draftRepository.deleteById(draft.getId());
        } catch (Exception e) {
            log.warn("回滚新版 Plan 草稿失败 draftId={}: {}", draft.getId(), e.getMessage());
        }
        throw new BusinessException(ResultCode.BUSINESS_ERROR,
                "该规划已被新的规划替代，请刷新后重试");
    }

    private void requireStatus(AiPageDraftDoc draft, String expected, String message) {
        if (!expected.equals(draft.getStatus())) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, message);
        }
    }

    private int safeRound(Integer round) {
        return round == null || round < 1 ? 1 : round;
    }

    private JsonNode resolvePreviousPlan(JsonNode basePlan, AiPageDraftDoc parent) {
        if (basePlan != null && !basePlan.isNull()) {
            if (!basePlan.isObject()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "basePlan 必须是 JSON 对象");
            }
            if (aiJson.writeBytes(basePlan).length > MAX_BASE_PLAN_BYTES) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "basePlan 超过 "
                        + (MAX_BASE_PLAN_BYTES / 1024) + " KB 上限");
            }
            return basePlan;
        }
        JsonNode stored = aiJson.tryRead(parent.getPlanJson());
        if (stored == null || !stored.isObject()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "上一版规划内容不可用，请重新发起规划");
        }
        return stored;
    }

    private void validateFeedback(String feedback) {
        if (feedback != null && feedback.length() > MAX_FEEDBACK_CHARS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "feedback 不能超过 " + MAX_FEEDBACK_CHARS + " 字符");
        }
    }

    /**
     * answers 与上一版 openQuestions 同序；空串表示未回答，不参与再规划。
     */
    private List<ReplanAnswer> buildAnswers(List<String> rawAnswers, JsonNode previousPlan) {
        if (rawAnswers == null || rawAnswers.isEmpty()) {
            return List.of();
        }
        if (rawAnswers.size() > MAX_ANSWERS) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "answers 最多 " + MAX_ANSWERS + " 项");
        }
        JsonNode questions = previousPlan == null ? null : previousPlan.get("openQuestions");
        List<ReplanAnswer> answers = new ArrayList<>();
        for (int i = 0; i < rawAnswers.size(); i++) {
            String raw = rawAnswers.get(i);
            if (!StringUtils.hasText(raw)) {
                continue;
            }
            String answer = raw.trim();
            if (answer.length() > MAX_ANSWER_CHARS) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "单条补充不能超过 " + MAX_ANSWER_CHARS + " 字符");
            }
            answers.add(new ReplanAnswer(questionAt(questions, i), answer));
        }
        return answers;
    }

    private String questionAt(JsonNode questions, int index) {
        if (questions == null || !questions.isArray() || index >= questions.size()) {
            return "";
        }
        JsonNode item = questions.get(index);
        if (item == null || item.isNull()) {
            return "";
        }
        if (item.isValueNode()) {
            return item.asText();
        }
        if (item.isObject()) {
            JsonNode text = item.get("question");
            if (text == null) {
                text = item.get("text");
            }
            if (text != null && text.isValueNode()) {
                return text.asText();
            }
        }
        return "";
    }

    /**
     * 再规划时把原始需求 + 已回答问题 + 补充要求一起检索，否则补充信息不会进入召回。
     */
    private String buildRetrieveQuery(String message, List<ReplanAnswer> answers, String feedback) {
        StringBuilder builder = new StringBuilder();
        appendLine(builder, message);
        for (ReplanAnswer answer : answers) {
            appendLine(builder, StringUtils.hasText(answer.question())
                    ? answer.question() + "：" + answer.answer() : answer.answer());
        }
        appendLine(builder, feedback);
        String query = builder.toString();
        return query.length() > MAX_RETRIEVE_QUERY_CHARS
                ? query.substring(0, MAX_RETRIEVE_QUERY_CHARS) : query;
    }

    private void appendLine(StringBuilder builder, String value) {
        if (!StringUtils.hasText(value)) {
            return;
        }
        if (builder.length() > 0) {
            builder.append('\n');
        }
        builder.append(value.trim());
    }

    private String joinText(String first, String second) {
        if (!StringUtils.hasText(first)) {
            return trimToNull(second);
        }
        if (!StringUtils.hasText(second)) {
            return first;
        }
        return first + "\n" + second;
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private Long parseLongOrNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private List<ChatMessage> loadHistory(String conversationId, Long userId) {
        if (!StringUtils.hasText(conversationId)) {
            return List.of();
        }
        conversationService.getOwned(conversationId, userId);
        List<com.free.ai.model.document.AiMessageDoc> docs = conversationService.recentMessages(
                conversationId, userId, properties.getLimits().getMaxHistoryMessages());
        return historyBuilder.build(docs, properties.getLimits().getMaxHistoryMessages(),
                properties.getLimits().getMaxHistoryChars());
    }

    private boolean normalizePlan(ObjectNode plan, List<String> warnings) {
        JsonNode sections = plan.get("sections");
        if (sections == null || !sections.isArray() || sections.isEmpty()) {
            return false;
        }
        if (!StringUtils.hasText(text(plan, "summary"))) {
            warnings.add("模型未返回 summary");
        }
        String confidence = text(plan, "confidence");
        if (!"high".equals(confidence) && !"medium".equals(confidence) && !"low".equals(confidence)) {
            plan.put("confidence", "medium");
            warnings.add("模型未返回合法的 confidence，已按 medium 处理");
        }
        if (!plan.has("risks") || !plan.get("risks").isArray()) {
            plan.putArray("risks");
        }
        if (!plan.has("openQuestions") || !plan.get("openQuestions").isArray()) {
            plan.putArray("openQuestions");
        }
        if (!plan.has("citations") || !plan.get("citations").isArray()) {
            plan.putArray("citations");
        }
        return true;
    }

    /**
     * 只保留检索结果里真实存在的 chunkId；未知引用丢弃并进 warnings。
     * <p>
     * 模型只被要求回 chunkId/documentTitle/reason，不会回正文，所以这里用检索结果补齐
     * snippet/headingPath，前端才能直接展示命中文本而不是一个空引用条。
     */
    private void correctCitations(ObjectNode plan, KnowledgeClient.RetrieveResult retrieved,
                                  List<String> warnings) {
        Map<String, KnowledgeClient.RetrievedChunk> byId = new LinkedHashMap<>();
        if (retrieved.chunks() != null) {
            retrieved.chunks().forEach(chunk -> byId.put(chunk.chunkId(), chunk));
        }
        int dropped = 0;
        JsonNode citations = plan.get("citations");
        ArrayNode corrected = aiJson.mapper().createArrayNode();
        if (citations != null && citations.isArray()) {
            for (JsonNode item : citations) {
                String chunkId = citationId(item);
                if (chunkId == null || !byId.containsKey(chunkId)) {
                    dropped++;
                    continue;
                }
                corrected.add(enrichCitation(item, byId.get(chunkId)));
            }
        }
        plan.set("citations", corrected);

        JsonNode sections = plan.get("sections");
        if (sections != null && sections.isArray()) {
            for (JsonNode section : sections) {
                if (!(section instanceof ObjectNode sectionNode)) {
                    continue;
                }
                JsonNode sectionCitations = sectionNode.get("citations");
                if (sectionCitations == null || !sectionCitations.isArray()) {
                    continue;
                }
                ArrayNode kept = aiJson.mapper().createArrayNode();
                for (JsonNode item : sectionCitations) {
                    String chunkId = citationId(item);
                    if (chunkId != null && byId.containsKey(chunkId)) {
                        kept.add(enrichCitation(item, byId.get(chunkId)));
                    } else {
                        dropped++;
                    }
                }
                sectionNode.set("citations", kept);
            }
        }
        if (dropped > 0) {
            warnings.add("已丢弃 " + dropped + " 条无法在检索结果中确认的引用");
        }
    }

    /**
     * 只去掉 pageId，保留 moduleId 和调用方自定义过滤条件。
     */
    private JsonNode withoutPageFilter(JsonNode filters) {
        if (filters == null || !filters.isObject()) {
            return filters;
        }
        ObjectNode relaxed = ((ObjectNode) filters).deepCopy();
        relaxed.remove("pageId");
        return relaxed;
    }

    private boolean hasPageFilter(JsonNode filters) {
        return filters != null && filters.isObject() && filters.hasNonNull("pageId");
    }

    /**
     * 把模型给的简版引用补成完整引用：保留 reason，补上检索侧才有的正文与定位信息。
     */
    private JsonNode enrichCitation(JsonNode item, KnowledgeClient.RetrievedChunk chunk) {
        ObjectNode node = item != null && item.isObject()
                ? ((ObjectNode) item).deepCopy()
                : aiJson.mapper().createObjectNode();
        node.put("chunkId", chunk.chunkId());
        putIfMissing(node, "documentId", chunk.documentId());
        putIfMissing(node, "documentTitle", chunk.documentTitle());
        putIfMissing(node, "headingPath", chunk.headingPath());
        node.put("version", chunk.version());
        String snippet = citationSnippet(chunk);
        if (StringUtils.hasText(snippet)) {
            node.put("snippet", snippet);
        }
        return node;
    }

    /**
     * 取一段可读的命中正文：优先检索侧的 snippet，退回 chunk 正文。
     * <p>
     * 检索侧按 maxCharsPerChunk 截断，最长可达 1200 字；引用条只展示 1–2 行，
     * 所以这里统一压平空白并截到 CITATION_SNIPPET_MAX，避免前端渲染成一大段。
     */
    private String citationSnippet(KnowledgeClient.RetrievedChunk chunk) {
        String source = StringUtils.hasText(chunk.snippet()) ? chunk.snippet() : chunk.text();
        if (!StringUtils.hasText(source)) {
            return null;
        }
        String flat = source.replaceAll("\\s+", " ").trim();
        return flat.length() <= CITATION_SNIPPET_MAX
                ? flat
                : flat.substring(0, CITATION_SNIPPET_MAX) + "…";
    }

    private void putIfMissing(ObjectNode node, String field, String value) {
        if (!StringUtils.hasText(value)) {
            return;
        }
        JsonNode existing = node.get(field);
        if (existing == null || existing.isNull() || !StringUtils.hasText(existing.asText())) {
            node.put(field, value);
        }
    }

    private String citationId(JsonNode item) {
        if (item == null || item.isNull()) {
            return null;
        }
        if (item.isTextual() || item.isNumber()) {
            return item.asText();
        }
        if (item.isObject()) {
            JsonNode id = item.get("chunkId");
            if (id == null) {
                id = item.get("citationId");
            }
            if (id != null && (id.isTextual() || id.isNumber())) {
                return id.asText();
            }
        }
        return null;
    }

    private String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return StringUtils.hasText(text) ? text : null;
    }

    private AiProperties.SceneOptions sceneOptions() {
        AiProperties.SceneOptions options = properties.getScenes().get(SCENE);
        if (options == null) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "AI 场景未配置: " + SCENE);
        }
        return options;
    }

    private String modelOf(AiProperties.SceneOptions options) {
        return StringUtils.hasText(options.getModel())
                ? options.getModel() : properties.getModels().effectiveDefaultModel();
    }

    private void ensureConfigured() {
        if (!properties.isEnabled()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "AI 功能已禁用");
        }
        if (!StringUtils.hasText(properties.getProvider().getApiKey())) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "AI 服务未配置密钥");
        }
    }
}

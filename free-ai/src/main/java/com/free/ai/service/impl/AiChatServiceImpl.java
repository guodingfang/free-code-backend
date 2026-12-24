package com.free.ai.service.impl;
import com.free.ai.service.support.AiStreamPayloadBuilder;
import com.free.ai.service.support.AiStreamSnapshot;
import com.free.ai.service.support.AiUsageCalculator;
import com.free.ai.service.support.ChatContextPreparer;
import com.free.ai.service.support.ResultParser;
import com.free.ai.service.support.ParsedResult;
import com.free.ai.service.support.SseEventWriter;
import com.free.ai.service.support.DeltaPacer;
import com.free.ai.service.AiChatService;
import com.free.ai.service.ConversationService;
import com.free.ai.service.EvalGrowthService;
import com.free.ai.service.QuotaService;
import com.free.ai.service.PageRepairService;
import com.free.ai.service.PageParseRepairService;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.chat.ChatChunk;
import com.free.ai.client.chat.ChatProvider;
import com.free.ai.client.chat.ChatRequest;
import com.free.ai.client.chat.MappedError;
import com.free.ai.client.chat.UpstreamErrorMapper;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiConversationDoc;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiMessageDoc;
import com.free.ai.model.dto.ChatStreamDTO;
import com.free.ai.model.vo.AiConfigVO;
import com.free.ai.prompt.HistoryBuilder;
import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.client.knowledge.ReferencePageClient;
import com.free.ai.scene.AiSceneHandler;
import com.free.ai.scene.SceneRegistry;
import com.free.ai.semantic.ComponentCatalogEnricher;
import com.free.ai.semantic.ComponentStyleNormalizer;
import com.free.ai.semantic.BindingNormalizer;
import com.free.ai.semantic.SchemaTreeNormalizer;
import com.free.ai.semantic.PageStyleNormalizer;
import com.free.ai.semantic.PlatformResourceCatalog;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.semantic.AssetGateway;
import com.free.ai.semantic.SemanticContextEnricher;
import com.free.ai.support.AiJson;
import com.free.ai.support.IssueSignatures;
import com.free.ai.support.QueryTexts;
import com.free.ai.validation.PageSchemaValidator;
import com.free.ai.validation.RepairPolicy;
import com.free.ai.validation.ValidationIssue;
import com.free.ai.validation.ValidationResult;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.common.security.EvalContext;
import com.free.common.security.LessonContext;
import com.free.common.security.TraceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiChatServiceImpl implements AiChatService {

    /**
     * 单次修复调用的最小超时。
     * <p>
     * 剩余预算可能只剩几百毫秒，若原样下传等于每次都立即失败、白记一轮修复；
     * 给一个下限，让「最后一点时间」还能尝试一次。
     */
    private static final long MIN_REPAIR_TIMEOUT_MS = 30_000L;

    private final AssetGateway assetGateway;
    private final AiProperties properties;
    private final SceneRegistry sceneRegistry;
    private final HistoryBuilder historyBuilder;
    private final com.free.ai.service.AiImageService aiImageService;
    private final ChatProvider chatProvider;
    private final ConversationService conversationService;
    private final QuotaService quotaService;
    private final ResultParser resultParser;
    private final AiJson aiJson;
    private final UpstreamErrorMapper errorMapper;
    private final PageSchemaValidator pageSchemaValidator;
    private final PageRepairService pageRepairService;
    private final PageParseRepairService pageParseRepairService;
    private final SemanticContextEnricher semanticContextEnricher;
    private final ChatContextPreparer contextPreparer;
    private final AiStreamPayloadBuilder payloadBuilder;
    private final PlatformResourceCatalog platformResourceCatalog;
    private final ComponentCatalogEnricher componentCatalogEnricher;
    private final ComponentCatalogProvider componentCatalogProvider;
    private final ReferencePageClient referencePageClient;
    private final com.free.ai.client.knowledge.ExemplarReporter exemplarReporter;
    private final BindingNormalizer bindingNormalizer;
    private final SchemaTreeNormalizer schemaTreeNormalizer;
    private final PageStyleNormalizer pageStyleNormalizer;
    private final ComponentStyleNormalizer componentStyleNormalizer;
    private final ScheduledExecutorService aiHeartbeatScheduler;
    private final Semaphore aiStreamSemaphore;
    private final EvalGrowthService evalGrowthService;

    public AiConfigVO config() {
        boolean enabled = isConfigured();
        String reason = null;
        if (!properties.isEnabled()) {
            reason = "AI 功能已禁用";
        } else if (!StringUtils.hasText(properties.getProvider().getApiKey())) {
            reason = "未配置 AI_API_KEY";
        }

        List<AiConfigVO.Scene> scenes = new ArrayList<>();
        for (AiSceneHandler handler : sceneRegistry.all()) {
            AiProperties.SceneOptions options = optionsFor(handler);
            scenes.add(AiConfigVO.Scene.builder()
                    .code(handler.code())
                    .name(handler.displayName())
                    .model(modelOf(options))
                    .jsonMode(options.isJsonMode())
                    .maxTokens(options.getMaxTokens())
                    .build());
        }

        Duration streamTimeout = streamTimeout();
        AiProperties.Stream streamOptions = properties.getStream();
        return AiConfigVO.builder()
                .enabled(enabled)
                .reason(reason)
                .provider(properties.getProvider().getName())
                .defaultModel(properties.getModels().effectiveDefaultModel())
                .models(properties.getModels().getAllowed())
                .scenes(scenes)
                .stream(AiConfigVO.Stream.builder()
                        .heartbeatSeconds(properties.getLimits().getHeartbeatSeconds())
                        .timeoutSeconds(streamTimeout.toSeconds())
                        .throttleEnabled(streamOptions.isThrottleEnabled())
                        .chunkChars(streamOptions.getChunkChars())
                        .intervalMs(durationToMillis(streamOptions.getInterval()))
                        .maxExtraDelayMs(durationToMillis(streamOptions.getMaxExtraDelay()))
                        .build())
                .limits(AiConfigVO.Limits.builder()
                        .maxInputChars(properties.getLimits().getMaxInputChars())
                        .maxContextBytes(properties.getLimits().getMaxContextBytes())
                        .dailyRequests(properties.getLimits().getDailyRequests())
                        .dailyTokens(properties.getLimits().getDailyTokens())
                        .build())
                .build();
    }

    public SseEmitter stream(ChatStreamDTO dto, Long userId) {
        // 用户真实等待从进入接口开始：包括准备阶段（配额/历史/资源目录/参考页/组件目录/写消息）。
        // 之前 startedAt 在准备完成后才记，latencyMs 低估了实际等待。
        // 修复预算仍以 LLM 开始计时（state.llmStartedAt），避免准备慢时把可用于修复的时间算少。
        long requestStartedAt = System.currentTimeMillis();
        ensureConfigured();

        AiSceneHandler scene = sceneRegistry.get(dto.getScene());
        AiProperties.SceneOptions options = optionsFor(scene);
        String requestedModel = modelOf(options);
        String promptVersion = scene.promptVersion();
        ChatContextPreparer.ContextInfo contextInfo = contextPreparer.validate(dto, scene);
        String pageId = contextPreparer.pageId(dto);

        // 会话归属/场景校验放在配额之前，避免为非法请求占用用户额度
        AiConversationDoc conversation = null;
        if (StringUtils.hasText(dto.getConversationId())) {
            conversation = conversationService.getOwned(dto.getConversationId(), userId);
            if (!scene.code().equals(conversation.getScene())
                    && !contextPreparer.compatibleScene(scene.code(), conversation.getScene())) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR, "会话场景与请求场景不一致");
            }
        }

        if (!aiStreamSemaphore.tryAcquire()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "AI 服务繁忙，请稍后再试");
        }

        QuotaService.QuotaTicket ticket = null;
        AiConversationDoc conversationRef = conversation;
        AiMessageDoc userMessage;
        List<com.free.ai.client.chat.ChatMessage> messages;
        List<String> enrichWarnings = new ArrayList<>();
        JsonNode platformResources = null;
        JsonNode referencePages = null;
        int citationCount = 0;
        int exemplarHitCount = 0;
        int referencePageCount = 0;
        // 用户原话：注入（变体/规则）只会出现在发给模型的 messages 里，
        // 不能回写进这里 —— 它要用于持久化消息、范例池检索键与埋点里的 userPrompt。
        String rawMessage = dto.getMessage();
        List<String> lessonIds = List.of();
        List<String> variantIds = List.of();
        String lessonSetHash = null;
        String variantSetHash = null;
        try {
            ticket = quotaService.acquire(userId);
            if (conversationRef == null) {
                conversationRef = conversationService.create(userId, scene.code(), pageId, dto.getMessage());
            } else if (StringUtils.hasText(pageId) && !pageId.equals(conversationRef.getPageId())) {
                conversationService.updatePageId(conversationRef.getId(), userId, pageId);
            }

            List<AiMessageDoc> historyDocs = conversationService.recentMessages(
                    conversationRef.getId(), userId, properties.getLimits().getMaxHistoryMessages());
            List<com.free.ai.client.chat.ChatMessage> history = historyBuilder.build(
                    historyDocs,
                    properties.getLimits().getMaxHistoryMessages(),
                    properties.getLimits().getMaxHistoryChars());

            // 页面场景：先注入真实资源目录（AI 助手直接生成时没有 Plan，模型只能靠它）
            if (scene.producesPageSchema()) {
                // page_generate_from_plan 的消息通常只有「请按已确认的规划生成完整 PageSchema」，
                // 真正的需求在 context.plan 里。资源目录、参考页、范例检索与记忆关键词闸门
                // 都拿 message 当查询；只用模板话会让带关键词的规则全部落空。
                // 这里拼一份「消息 + 规划摘要/章节/组件/交互」的查询文本，只用于找资料，不改消息本身。
                JsonNode planForQuery = dto.getContext().getExtra().get("plan");
                String knowledgeQuery = QueryTexts.withPlan(dto.getMessage(), planForQuery);
                PlatformResourceCatalog.CatalogResult catalog =
                        platformResourceCatalog.build(knowledgeQuery, contextPreparer.moduleId(dto));
                platformResources = catalog.payload();
                if (platformResources != null && !platformResources.isEmpty()) {
                    dto.getContext().getExtra().put("platformResources", platformResources);
                }
                enrichWarnings.addAll(catalog.warnings());
                contextPreparer.fillComponentCatalog(dto);
                referencePages = referencePageClient.fetch(knowledgeQuery, contextPreparer.moduleId(dto), 3);
                if (referencePages != null && !referencePages.isEmpty()) {
                    dto.getContext().getExtra().put("referencePages", referencePages);
                }
                // 知识传导链的两个分组依据，必须在生成**开始前**定下来：
                // 收尾时 context 已经改过（还注入了变体、语义补全），再数就数不准。
                // 参考页条数单列：它以前被写进 exemplarHitCount，
                // 于是 exemplarUplift 一直在度量"参考页有没有用"，而名字说的是范例池。
                referencePageCount = referencePages != null && referencePages.isArray()
                        ? referencePages.size() : 0;
                JsonNode citations = dto.getContext().getExtra().get("citations");
                citationCount = citations != null && citations.isArray() ? citations.size() : 0;
                // 所有"学到的知识"统一从 AssetGateway 出：变体 + 规则 + 范例提纲。
                // 这样只有一份预算、一个开关、一处去重 —— 而在此之前，
                // 变体绕过 LessonContext 单独拼进 message，导致"关掉注入后行为回到基线"
                // 这条验收永远不成立（关掉规则，变体还在）。
                if (LessonContext.enabled()) {
                    AssetGateway.Bundle assets = assetGateway.assemble(
                            AiQualityItem.LAYER_ACT, scene.code(), knowledgeQuery,
                            dto.getContext().getPageSchema(), contextPreparer.moduleId(dto));
                    if (!assets.isEmpty()) {
                        dto.setAddendum(assets.block());
                        lessonIds = assets.itemIds();
                        variantIds = assets.variantIds();
                        exemplarHitCount = assets.exemplarIds().size();
                        lessonSetHash = assets.hash();
                        // 指纹里单独留一项变体哈希：整块哈希已经包含它，但变体状态是
                        // 独立变化的（人随时可能采纳/停用），分开记才能解释"指纹为什么变了"。
                        variantSetHash = variantIds.isEmpty() ? null : variantHash(variantIds);
                    }
                }
                // 用户消息保持原话：注入只出现在 addendum 里。
                // 直接改写 message 会让持久化的用户消息里凭空多出一段系统指令，
                // 而范例池又拿那条消息当检索键 —— 于是越搜越偏（既有缺陷，一并修掉）。
                dto.setMessage(rawMessage);
            }

            // 再补齐 Plan 引用到的字典项 / 数据源契约 / 指标定义
            if (scene.producesPageSchema()) {
                JsonNode plan = dto.getContext().getExtra().get("plan");
                SemanticContextEnricher.EnrichResult enriched = semanticContextEnricher.enrich(plan);
                if (enriched.payload() != null && !enriched.payload().isEmpty()) {
                    enriched.payload().fields().forEachRemaining(entry ->
                            dto.getContext().getExtra().put(entry.getKey(), entry.getValue()));
                }
                enrichWarnings.addAll(enriched.warnings());
            }

            messages = scene.buildMessages(dto, history);
            // 参考图：把最后一条 user 消息换成多模态（imageIds 为空时原样返回）
            messages = aiImageService.decorate(messages, dto.getImageIds(), userId);

            userMessage = buildUserMessage(conversationRef, rawMessage, dto, scene,
                    userId, requestedModel, promptVersion);
            conversationService.saveMessage(userMessage);
        } catch (RuntimeException e) {
            if (ticket != null) {
                quotaService.release(ticket);
            }
            aiStreamSemaphore.release();
            throw e;
        }

        long preparedAt = System.currentTimeMillis();
        int messageCount = messages.size();
        int lastIndex = Math.max(0, messageCount - 1);
        int systemChars = messageCount > 0 ? textLength(messages.get(0)) : 0;
        int userChars = messageCount > 0 ? textLength(messages.get(lastIndex)) : 0;
        int historyChars = 0;
        for (int i = 1; i < lastIndex; i++) {
            historyChars += textLength(messages.get(i));
        }
        // 一条 INFO 就能回答「这次慢/大在哪」：准备用了多久、提示词由哪几块组成
        log.info("AI 请求准备 scene={} prepMs={} systemChars={} historyMsgs={} historyChars={} "
                        + "userChars={} inputContextBytes={}",
                scene.code(), preparedAt - requestStartedAt, systemChars,
                Math.max(0, messageCount - 2), historyChars, userChars, contextInfo.contextBytes());

        long timeoutMs = Math.max(30_000L, streamTimeout().toMillis());
        SseEmitter emitter;
        try {
            emitter = new SseEmitter(timeoutMs);
        } catch (RuntimeException e) {
            quotaService.release(ticket);
            aiStreamSemaphore.release();
            throw e;
        }

        SseEventWriter writer = new SseEventWriter(emitter, aiJson);
        StreamState state = new StreamState();
        state.userId = userId;
        state.conversationId = conversationRef.getId();
        state.userMessageId = userMessage.getId();
        state.messageId = new ObjectId().toHexString();
        state.sceneCode = scene.code();
        state.pageId = pageId != null ? pageId : conversationRef.getPageId();
        // 用用户原话，不是被注入改写过的 dto.message：
        // 范例池拿它当检索键，埋点拿它做归因，两者都不该看到系统注入的文本。
        state.userPrompt = rawMessage;
        state.lessonIds = lessonIds;
        state.variantIds = variantIds;
        state.lessonSetHash = lessonSetHash;
        state.variantSetHash = variantSetHash;
        // 规则注入开关在请求线程读一次：收尾线程读 ThreadLocal 只会拿到 null
        state.lessonsMode = LessonContext.mode();
        state.moduleId = contextPreparer.moduleId(dto);
        state.selectedElementId = dto.getContext().getSelectedElementId();
        state.scene = scene;
        state.options = options;
        state.requestedModel = requestedModel;
        state.promptVersion = promptVersion;
        // 在请求线程捕获评测标记：收尾线程读不到 ThreadLocal
        state.evalRunId = EvalContext.getRunId();
        state.metricSource = EvalContext.isEval()
                ? AiGenMetric.SOURCE_EVAL : AiGenMetric.SOURCE_USER;
        // 上游追踪 id 同理，必须在此刻取；它决定采用率能否精确挂回这次生成
        state.traceId = TraceContext.getTraceId();
        state.contextBytes = contextInfo.contextBytes();
        state.inputSchemaBytes = contextInfo.schemaBytes();
        state.writer = writer;
        state.ticket = ticket;
        state.startedAt = requestStartedAt;
        // LLM 真正开始的时间：修复预算按它算，保证准备阶段变慢不会挤压修复窗口
        state.llmStartedAt = System.currentTimeMillis();
        state.enrichWarnings = enrichWarnings;
        state.platformResources = platformResources;
        state.referencePages = referencePages;
        state.citationCount = citationCount;
        state.exemplarHitCount = exemplarHitCount;
        state.referencePageCount = referencePageCount;
        state.componentCatalog = dto.getContext() == null ? null : dto.getContext().getComponentCatalog();
        state.requestMessages = messages;
        AiProperties.Stream streamOptions = properties.getStream();
        state.deltaPacer = streamOptions.isThrottleEnabled()
                ? new DeltaPacer(streamOptions.getChunkChars(), streamOptions.getInterval(),
                        streamOptions.getMaxExtraDelay(), streamOptions.getMaxBufferChars(),
                        writer::delta, writer::isClosed)
                : null;

        registerCallbacks(emitter, state);
        if (!writer.event("meta", payloadBuilder.meta(snapshot(state)))) {
            abort(state);
            return emitter;
        }

        startHeartbeat(state);

        if (state.finalized.get()) {
            return emitter;
        }

        ChatRequest request = ChatRequest.builder()
                .model(requestedModel)
                .messages(messages)
                .temperature(options.getTemperature())
                .maxTokens(options.getMaxTokens())
                .jsonMode(options.isJsonMode())
                .build();

        Flux<ChatChunk> flux;
        try {
            flux = chatProvider.stream(request);
        } catch (Exception e) {
            finalizeError(state, e);
            return emitter;
        }

        try {
            Disposable disposable = flux
                    .timeout(idleTimeout())
                    .doOnComplete(() -> state.upstreamCompleted = true)
                    .take(streamTimeout())
                    .publishOn(Schedulers.boundedElastic())
                    .subscribe(
                            chunk -> onChunk(state, chunk),
                            error -> finalizeError(state, error),
                            () -> finalizeSuccess(state));
            state.disposable = disposable;
        } catch (Exception e) {
            finalizeError(state, e);
        }
        return emitter;
    }

    private void onChunk(StreamState state, ChatChunk chunk) {
        if (state.finalized.get() || chunk == null || chunk.isDone()) {
            return;
        }
        if (StringUtils.hasText(chunk.getReasoningContent())) {
            state.reasoning.append(chunk.getReasoningContent());
            if (!state.writer.reasoning(chunk.getReasoningContent())) {
                abort(state);
                return;
            }
        }
        if (StringUtils.hasText(chunk.getContent())) {
            state.content.append(chunk.getContent());
            boolean sent = state.deltaPacer != null
                    ? state.deltaPacer.accept(chunk.getContent())
                    : state.writer.delta(chunk.getContent());
            if (!sent) {
                abort(state);
                return;
            }
        }
        if (StringUtils.hasText(chunk.getFinishReason())) {
            state.finishReason = chunk.getFinishReason();
        }
        if (chunk.getUsage() != null) {
            state.usage = chunk.getUsage();
        }
        if (StringUtils.hasText(chunk.getUpstreamModel())) {
            state.upstreamModel = chunk.getUpstreamModel();
        }
    }

    private void finalizeSuccess(StreamState state) {
        if (!state.finalized.compareAndSet(false, true)) {
            return;
        }
        try {
            cancelHeartbeat(state);
            // 收尾阶段还要做校验 / 自动修复 / 落库 / 推 done，可能持续几十秒，先续一次锁
            quotaService.renew(state.ticket);
            doFinalizeSuccess(state);
        } catch (RuntimeException e) {
            log.error("AI 流收尾失败 conversationId={}, scene={}", state.conversationId, state.sceneCode, e);
            // 收尾自身抛异常也必须留一条观测：否则这类失败既不进样本也不进告警，彻底隐形
            recordGrowthMetric(state, null, AiGenMetric.OUTCOME_ERROR,
                    "收尾异常: " + e.getMessage(),
                    System.currentTimeMillis() - state.startedAt, currentTokens(state), false);
            state.writer.complete();
        } finally {
            // 无论收尾是否抛异常都必须释放流锁与并发信号量：
            // 漏放会让同一用户被自己的上一把锁挡住（1200 上一条请求仍在生成），直到 TTL 过期
            release(state, currentTokens(state));
            disposeUpstream(state);
        }
    }

    private void doFinalizeSuccess(StreamState state) {
        String content = state.content.toString();
        String reasoning = state.reasoning.toString();
        AiUsageCalculator.Usage usage = usage(state, content, reasoning);

        // take(streamTimeout()) 正常完成时上游其实还没结束：按前端契约发 error（retryable=true），
        // 不再用 done + truncated 表示总超时。
        if (!state.upstreamCompleted) {
            state.finishReason = "timeout";
            String message = "AI 生成超时（超过 " + streamTimeout().toSeconds() + " 秒），请重试";
            persistTerminal(state, "failed", 1200, message, true, usage);
            sendError(state, 1200, message, true, StringUtils.hasText(content));
            state.writer.complete();
            release(state, usage.totalTokens());
            disposeUpstream(state);
            // 失败也要进统计：否则「样本数」只数成功，成功率无从计算
            recordGrowthMetric(state, null, AiGenMetric.OUTCOME_TIMEOUT, "1200: " + message,
                    System.currentTimeMillis() - state.startedAt, usage.totalTokens(), true);
            log.warn("AI 流总超时 conversationId={}, scene={}, partialChars={}, tokens={}",
                    state.conversationId, state.sceneCode, content.length(), usage.totalTokens());
            return;
        }

        boolean lengthLimited = "length".equals(state.finishReason);
        boolean truncated = lengthLimited;
        if (!StringUtils.hasText(content)) {
            String message = lengthLimited
                    ? "AI 输出达到长度上限（max_tokens=" + state.options.getMaxTokens()
                    + "），未能返回可用内容；请缩小需求范围后重试"
                    : "模型未返回内容，请稍后重试";
            persistTerminal(state, "failed", 1200, message, truncated, usage);
            sendError(state, 1200, message, true, false);
            state.writer.complete();
            release(state, usage.totalTokens());
            recordGrowthMetric(state, null, AiGenMetric.OUTCOME_EMPTY, "1200: " + message,
                    System.currentTimeMillis() - state.startedAt, usage.totalTokens(), truncated);
            log.warn("AI 流无内容 conversationId={}, scene={}, finishReason={}",
                    state.conversationId, state.sceneCode, state.finishReason);
            return;
        }

        ParsedResult parsed;
        try {
            parsed = state.scene.parse(content, properties.getLimits().getMaxSchemaBytes());
        } catch (Exception e) {
            parsed = ParsedResult.raw(content, "解析模型输出失败");
        }
        // 页面场景：原文不是合法 JSON 时，先做一轮“只修 JSON”的非流式补全
        if (!parsed.isParseOk() && !truncated && state.scene != null
                && state.scene.producesPageSchema() && parseRepairBudgetLeft(state)) {
            PageParseRepairService.RepairOutcome parseOutcome =
                    pageParseRepairService.repair(content, parsed.getWarnings(),
                            state.requestMessages, remainingBudget(state));
            if (parseOutcome != null) {
                parsed = parseOutcome.parsed();
                content = parsed.getRawContent() != null ? parsed.getRawContent() : content;
                state.parseRepairRounds = 1;
                state.repairPromptTokens += parseOutcome.promptTokens();
                state.repairCompletionTokens += parseOutcome.completionTokens();
                if (parsed.getWarnings() == null) {
                    parsed.setWarnings(new ArrayList<>());
                }
                parsed.getWarnings().add("原始输出不是合法 JSON，已自动修复为完整 JSON，请复核");
            }
        }
        if (parsed.getWarnings() == null) {
            parsed.setWarnings(new ArrayList<>());
        }
        if (state.enrichWarnings != null) {
            for (String warning : state.enrichWarnings) {
                if (!parsed.getWarnings().contains(warning)) {
                    parsed.getWarnings().add(warning);
                }
            }
        }
        String byteLimitMessage = "生成结果超过 " + properties.getLimits().getMaxSchemaBytes()
                + " 字节上限，应用前请确认完整性";
        if (parsed.getSchemaBytes() > properties.getLimits().getMaxSchemaBytes()) {
            truncated = true;
            if (!parsed.getWarnings().contains(byteLimitMessage)) {
                parsed.getWarnings().add(byteLimitMessage);
            }
        }
        String truncatedMessage = null;
        if (lengthLimited) {
            truncatedMessage = AiUsageCalculator.tokenLimitMessage(state.options.getMaxTokens());
            if (!parsed.getWarnings().contains(truncatedMessage)) {
                parsed.getWarnings().add(truncatedMessage);
            }
        } else if (truncated) {
            truncatedMessage = byteLimitMessage;
        }

        // 页面场景：结构 + 引用校验；可修复错误最多回喂 1 轮
        ValidationOutcome validationOutcome = validateAndRepair(state, parsed, content, truncated);
        content = validationOutcome.content();
        parsed = validationOutcome.parsed();
        state.repairRounds = validationOutcome.repairRounds();
        usage = usage(state, content, reasoning);

        LocalDateTime now = LocalDateTime.now();
        AiMessageDoc assistant = buildAssistantDoc(
                state, "final", content, parsed, usage, truncated, null, null, now);
        boolean saved = saveAssistant(assistant);
        if (!saved) {
            parsed.getWarnings().add("会话记录保存失败，刷新后可能看不到本次结果");
        }

        long durationMs = System.currentTimeMillis() - state.startedAt;
        boolean sent = state.writer.event("done", payloadBuilder.done(snapshot(state), content, parsed, usage,
                truncated, truncatedMessage, durationMs));
        state.writer.complete();
        release(state, usage.totalTokens());

        recordGrowthMetric(state, parsed, AiGenMetric.OUTCOME_SUCCESS, null,
                durationMs, usage.totalTokens(), truncated);
        recordExemplar(state, parsed);

        if (sent) {
            log.info("AI 流完成 conversationId={}, scene={}, model={}, tokens={}, durationMs={}, resultType={}, saved={}",
                    state.conversationId, state.sceneCode, state.requestedModel,
                    usage.totalTokens(), durationMs, parsed.getType(), saved);
        } else {
            log.info("AI 流完成但客户端已断开 conversationId={}, scene={}, tokens={}, saved={}",
                    state.conversationId, state.sceneCode, usage.totalTokens(), saved);
        }
    }

    /**
     * 页面场景的确定性校验与最多 1 轮修复。
     * <p>
     * 截断结果不修复（schema 本身不完整）；已耗时接近总预算时跳过修复，
     * 直接把当前结果和原始 validation 返回前端。
     */
    private ValidationOutcome validateAndRepair(StreamState state, ParsedResult parsed,
                                                String content, boolean truncated) {
        AiProperties.Validation config = properties.getValidation();
        if (config == null || !config.isEnabled() || state.scene == null
                || !state.scene.producesPageSchema() || !parsed.isParseOk()
                || parsed.getSchema() == null || !parsed.getSchema().isObject()) {
            return new ValidationOutcome(content, parsed, 0);
        }

        // 先按 elementsMap 重建树、按 childTypes 修正嵌套，再补数据映射
        List<String> treeWarnings = schemaTreeNormalizer.normalize(
                parsed.getSchema(), state.componentCatalog);
        if (!treeWarnings.isEmpty()) {
            if (parsed.getWarnings() == null) {
                parsed.setWarnings(new ArrayList<>());
            }
            parsed.getWarnings().addAll(treeWarnings);
        }
        List<String> bindingWarnings = bindingNormalizer.apply(parsed.getSchema(), state.referencePages);
        if (!bindingWarnings.isEmpty()) {
            if (parsed.getWarnings() == null) {
                parsed.setWarnings(new ArrayList<>());
            }
            parsed.getWarnings().addAll(bindingWarnings);
        }
        pageStyleNormalizer.apply(parsed.getSchema());
        List<String> componentStyleWarnings = componentStyleNormalizer.apply(parsed.getSchema());
        if (!componentStyleWarnings.isEmpty()) {
            if (parsed.getWarnings() == null) {
                parsed.setWarnings(new ArrayList<>());
            }
            parsed.getWarnings().addAll(componentStyleWarnings);
        }

        ValidationResult result = safeValidate(parsed);
        int rounds = 0;
        int maxRounds = Math.max(0, config.getMaxRepairRounds());
        long budget = streamTimeout().toMillis();
        double ratio = Math.max(0.1, Math.min(0.95, config.getRepairBudgetRatio()));

        // 多轮修复：每轮都重新校验，直到零错误 / 轮次用尽 / 预算不足。
        // 每次循环前重算预算 —— 早期实现只在进循环前算一次，
        // 多轮时最后一轮可能已经超出总超时预算。
        while (!truncated && rounds < maxRounds && needsRepair(result)) {
            // 预算从 LLM 开始算，不把准备阶段（资源/目录/检索/写消息）算进修复窗口
            long elapsed = System.currentTimeMillis() - state.llmStartedAt;
            long budgetDeadline = (long) (budget * ratio);
            if (elapsed >= budgetDeadline) {
                log.info("页面校验修复提前结束（预算不足） conversationId={}, rounds={}, elapsedMs={}",
                        state.conversationId, rounds, elapsed);
                break;
            }
            // 把「剩余预算」交给修复调用：单次修复不能超出总预算，
            // 否则一次慢修复就会顶穿 SSE 总超时（实测 240s 顶死，前端收不到任何事件）。
            // 上限取剩余预算，下限给 30s，避免剩余过少时每次都被立刻掐断。
            long remainingMs = Math.max(MIN_REPAIR_TIMEOUT_MS, budgetDeadline - elapsed);
            PageRepairService.RepairOutcome outcome =
                    pageRepairService.repair(parsed.getSchema(), result,
                            state.platformResources, state.referencePages,
                            java.time.Duration.ofMillis(remainingMs));
            if (outcome == null || outcome.parsed() == null || !outcome.parsed().isParseOk()
                    || outcome.parsed().getSchema() == null || !outcome.parsed().getSchema().isObject()) {
                // 修复没产出可用结果：保留原结果，别把好的换坏的
                log.warn("页面校验自动修复未产出可用结果，保留原始结果 conversationId={}, errors={}",
                        state.conversationId,
                        result.getErrors() == null ? 0 : result.getErrors().size());
                break;
            }
            ParsedResult repaired = outcome.parsed();
            if (repaired.getWarnings() == null) {
                repaired.setWarnings(new ArrayList<>());
            }
            if (parsed.getWarnings() != null) {
                for (String warning : parsed.getWarnings()) {
                    if (!repaired.getWarnings().contains(warning)) {
                        repaired.getWarnings().add(warning);
                    }
                }
            }
            state.repairPromptTokens += outcome.promptTokens();
            state.repairCompletionTokens += outcome.completionTokens();
            parsed = repaired;
            content = repaired.getRawContent() != null ? repaired.getRawContent() : content;
            rounds++;
            result = safeValidate(parsed);
            log.info("页面校验自动修复第 {} 轮完成 conversationId={}, scene={}, "
                            + "validated={}, errors={}, warnings={}",
                    rounds, state.conversationId, state.sceneCode, result.isValidated(),
                    result.getErrors() == null ? 0 : result.getErrors().size(),
                    result.getWarnings() == null ? 0 : result.getWarnings().size());
        }
        if (rounds > 0) {
            parsed.getWarnings().add("已自动修复 " + rounds + " 轮，请复核修改内容");
        }

        parsed.setValidated(result.isValidated());
        parsed.setValidation(result);
        return new ValidationOutcome(content, parsed, rounds);
    }

    /**
     * 这一轮结果是否值得再修一次，规则见 {@link RepairPolicy}。
     */
    private boolean needsRepair(ValidationResult result) {
        return RepairPolicy.needsRepair(result);
    }

    private boolean parseRepairBudgetLeft(StreamState state) {
        AiProperties.Validation config = properties.getValidation();
        double ratio = config == null ? 0.7 : Math.max(0.1, Math.min(0.95,
                config.getRepairBudgetRatio()));
        long elapsed = System.currentTimeMillis() - state.llmStartedAt;
        return elapsed < (long) (streamTimeout().toMillis() * ratio);
    }

    /**
     * 本轮还能用于「修复」的剩余时间。
     * <p>
     * 修复调用必须被这个值约束：早期修复用的是 provider 整体超时
     * （与 SSE 总超时同量级），一次慢修复就能顶穿总预算，
     * 表现是 SSE 在 240s 处直接超时、前端一个事件都收不到。
     */
    private Duration remainingBudget(StreamState state) {
        AiProperties.Validation config = properties.getValidation();
        double ratio = config == null ? 0.7 : Math.max(0.1, Math.min(0.95,
                config.getRepairBudgetRatio()));
        long deadline = (long) (streamTimeout().toMillis() * ratio);
        long elapsed = System.currentTimeMillis() - state.llmStartedAt;
        return Duration.ofMillis(Math.max(MIN_REPAIR_TIMEOUT_MS, deadline - elapsed));
    }

    private ValidationResult safeValidate(ParsedResult parsed) {
        try {
            return pageSchemaValidator.validate(parsed.getSchema());
        } catch (Exception e) {
            log.warn("PageSchema 校验失败，按未完全校验返回: {}", e.getMessage());
            return ValidationResult.builder()
                    .validated(false)
                    .errors(new ArrayList<>())
                    .warnings(new ArrayList<>())
                    .catalogCoverage("low")
                    .build();
        }
    }

    private record ValidationOutcome(String content, ParsedResult parsed, int repairRounds) {
    }

    private void finalizeError(StreamState state, Throwable throwable) {
        if (!state.finalized.compareAndSet(false, true)) {
            return;
        }
        try {
            cancelHeartbeat(state);
            disposeUpstream(state);
            doFinalizeError(state, throwable);
        } catch (RuntimeException e) {
            log.error("AI 流失败收尾异常 conversationId={}, scene={}", state.conversationId, state.sceneCode, e);
            state.writer.complete();
        } finally {
            release(state, currentTokens(state));
            disposeUpstream(state);
        }
    }

    private void doFinalizeError(StreamState state, Throwable throwable) {
        String content = state.content.toString();
        String reasoning = state.reasoning.toString();
        AiUsageCalculator.Usage usage = usage(state, content, reasoning);
        MappedError mapped = errorMapper.map(throwable);

        persistTerminal(state, "failed", mapped.code(), mapped.message(),
                "length".equals(state.finishReason), usage);
        boolean partial = StringUtils.hasText(content);
        sendError(state, mapped.code(), mapped.message(), mapped.retryable(), partial);
        state.writer.complete();
        release(state, usage.totalTokens());
        recordGrowthMetric(state, null, AiGenMetric.OUTCOME_ERROR,
                mapped.code() + ": " + mapped.message(),
                System.currentTimeMillis() - state.startedAt, usage.totalTokens(), false);

        log.warn("AI 流失败 conversationId={}, scene={}, code={}, error={}: {}",
                state.conversationId, state.sceneCode, mapped.code(),
                throwable.getClass().getSimpleName(), throwable.getMessage());
    }

    /**
     * 客户端断开 / emitter 超时：不发送 done/error，保存已收到的 partial content。
     */
    private void abort(StreamState state) {
        if (!state.finalized.compareAndSet(false, true)) {
            return;
        }
        try {
            cancelHeartbeat(state);
            disposeUpstream(state);
            String content = state.content.toString();
            String reasoning = state.reasoning.toString();
            AiUsageCalculator.Usage usage = usage(state, content, reasoning);
            persistTerminal(state, "cancelled", null, null,
                    "length".equals(state.finishReason), usage);
            state.writer.complete();

            // 客户端断开也要记：否则"用户等不及关掉了"这类失败完全不可见，
            // 而它恰恰是超时之外最常见的失败形态。
            recordGrowthMetric(state, null, AiGenMetric.OUTCOME_CANCELLED, "客户端断开或流被中断",
                    System.currentTimeMillis() - state.startedAt, usage.totalTokens(), false);

            log.info("AI 流被中断 conversationId={}, scene={}, partialChars={}, tokens={}",
                    state.conversationId, state.sceneCode, content.length(), usage.totalTokens());
        } catch (RuntimeException e) {
            log.error("AI 流中断收尾异常 conversationId={}, scene={}", state.conversationId, state.sceneCode, e);
            recordGrowthMetric(state, null, AiGenMetric.OUTCOME_CANCELLED,
                    "收尾异常: " + e.getMessage(),
                    System.currentTimeMillis() - state.startedAt, currentTokens(state), false);
            state.writer.complete();
        } finally {
            release(state, currentTokens(state));
        }
    }

    private void persistTerminal(StreamState state, String status, Integer errorCode,
                                 String errorMessage, boolean truncated, AiUsageCalculator.Usage usage) {
        AiMessageDoc assistant = buildAssistantDoc(
                state, status, state.content.toString(), null, usage, truncated,
                errorCode, errorMessage, LocalDateTime.now());
        saveAssistant(assistant);
    }

    private boolean saveAssistant(AiMessageDoc assistant) {
        try {
            conversationService.saveMessage(assistant);
            return true;
        } catch (Exception e) {
            log.warn("保存 AI assistant 消息失败 conversationId={}: {}",
                    assistant.getConversationId(), e.getMessage());
            return false;
        }
    }

    private AiMessageDoc buildAssistantDoc(StreamState state, String status, String content,
                                           ParsedResult parsed, AiUsageCalculator.Usage usage, boolean truncated,
                                           Integer errorCode, String errorMessage, LocalDateTime completedAt) {
        AiMessageDoc doc = new AiMessageDoc();
        doc.setId(state.messageId);
        doc.setConversationId(state.conversationId);
        doc.setUserId(String.valueOf(state.userId));
        doc.setRole("assistant");
        doc.setScene(state.sceneCode);
        doc.setContent(content);
        doc.setExplanation(parsed == null ? null : parsed.getExplanation());
        doc.setStatus(status);
        doc.setModel(state.requestedModel);
        doc.setUpstreamModel(state.upstreamModel);
        doc.setPromptVersion(state.promptVersion);
        doc.setFinishReason(state.finishReason);
        doc.setPromptTokens(usage.promptTokens());
        doc.setCompletionTokens(usage.completionTokens());
        doc.setTotalTokens(usage.totalTokens());
        doc.setUsageEstimated(usage.estimated());
        doc.setSchemaHash(parsed == null ? null : parsed.getSchemaHash());
        doc.setResultSchemaBytes(parsed == null ? 0 : parsed.getSchemaBytes());
        doc.setResultType(parsed == null ? null : parsed.getType());
        doc.setTruncated(truncated);
        doc.setReasoningChars(state.reasoning.length());
        doc.setErrorCode(errorCode);
        doc.setErrorMessage(errorMessage);
        doc.setCreatedAt(LocalDateTime.ofInstant(
                Instant.ofEpochMilli(state.startedAt), ZoneId.systemDefault()));
        doc.setCompletedAt(completedAt);
        return doc;
    }

    private AiMessageDoc buildUserMessage(AiConversationDoc conversation, String rawMessage,
                                          ChatStreamDTO dto,
                                          AiSceneHandler scene, Long userId,
                                          String requestedModel, String promptVersion) {
        AiMessageDoc message = new AiMessageDoc();
        message.setId(new ObjectId().toHexString());
        message.setConversationId(conversation.getId());
        message.setUserId(String.valueOf(userId));
        message.setRole("user");
        message.setScene(scene.code());
        // 存用户原话：注入的变体与规则只属于"这一次发给模型的消息"，
        // 不是用户说过的话。写进这里会让历史回放、列表预览、范例池检索键全部失真。
        message.setContent(rawMessage);
        // 只存 id 不存 base64：历史回放不带图（见 HistoryBuilder 注释），这里仅供前端展示「本轮用过哪张图」
        message.setImageIds(dto.getImageIds());
        message.setStatus("final");
        message.setModel(requestedModel);
        message.setPromptVersion(promptVersion);
        message.setCreatedAt(LocalDateTime.now());
        return message;
    }

    private AiStreamSnapshot snapshot(StreamState state) {
        return new AiStreamSnapshot(state.conversationId, state.userMessageId,
                state.messageId, state.sceneCode, state.requestedModel,
                state.promptVersion, state.startedAt, state.finishReason, state.upstreamModel,
                state.repairRounds, state.parseRepairRounds, state.reasoning.length());
    }

    private AiUsageCalculator.Usage usage(StreamState state, String content, String reasoning) {
        return AiUsageCalculator.calculate(state.usage, state.repairPromptTokens,
                state.repairCompletionTokens, content, reasoning);
    }

    private static int textLength(com.free.ai.client.chat.ChatMessage message) {
        if (message == null) {
            return 0;
        }
        String text = message.text();
        return text == null ? 0 : text.length();
    }

    private void sendError(StreamState state, int code, String message,
                            boolean retryable, boolean partial) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        error.put("retryable", retryable);
        error.put("conversationId", state.conversationId);
        error.put("messageId", state.messageId);
        error.put("partial", partial);
        state.writer.event("error", error);
    }

    private void release(StreamState state, int totalTokens) {
        if (!state.released.compareAndSet(false, true)) {
            return;
        }
        quotaService.addTokens(state.ticket, totalTokens);
        quotaService.release(state.ticket);
        aiStreamSemaphore.release();
    }

    /**
     * 记录一次生成的观测点（自成长看板的数据来源）。
     * <p>
     * 只记判定指标，不存 schema / prompt 原文：单条几百字节，
     * 一天几十条也撑不爆 Mongo。
     * <p>
     * 指纹 = 模型 + prompt 版本 + 场景。它把「指标变化」归因到具体变量；
     * 没有它，换模型与改 prompt 会落在同一条曲线上，趋势等于噪声。
     * <p>
     * <b>成功与失败都要记</b>（{@code outcome} 区分）。早期只在成功收尾写一条，
     * 于是「样本数」其实是「成功数」，超时和空响应根本不进分母——
     * 那会让零错率在"十次错三次"的时候依然显示 100%。
     *
     * @param outcome      {@link AiGenMetric#OUTCOME_SUCCESS} 等常量；
     *                     失败时 {@code parsed} 为 null，只记状态与耗时
     * @param errorMessage 失败原因摘要（成功传 null）；用于"失败 30%"的下钻与归因
     */
    private void recordGrowthMetric(StreamState state, ParsedResult parsed, String outcome,
                                    String errorMessage, long durationMs, int totalTokens,
                                    boolean truncated) {
        // 一次生成只记一条：收尾可能从成功路径抛异常后被失败路径再兜一次，
        // 不加这道闸门就会双计，样本数与成功率同时失真。
        if (!state.metricRecorded.compareAndSet(false, true)) {
            return;
        }
        try {
            AiGenMetric metric = new AiGenMetric();
            metric.setScene(state.sceneCode);
            metric.setUserId(state.userId);
            metric.setOutcome(outcome);
            metric.setErrorMessage(truncateMessage(errorMessage));
            metric.setSource(state.metricSource);
            // 会话/消息 id 是把「用户最后怎么用它」回写到这次生成上的唯一钥匙
            metric.setConversationId(state.conversationId);
            metric.setMessageId(state.messageId);
            // 上游追踪 id：Agent 传自己的 runId 过来，前端凭它精确上报采用率
            metric.setTraceId(state.traceId);
            // 知识传导链：没有这两个数，"知识库提升了质量"永远只是信仰
            metric.setCitationCount(state.citationCount);
            metric.setExemplarHitCount(state.exemplarHitCount);
            metric.setReferencePageCount(state.referencePageCount);
            metric.setRepairRounds(state.repairRounds);
            metric.setParseRepaired(state.parseRepairRounds > 0);
            metric.setTruncated(truncated);
            metric.setLatencyMs(durationMs);
            metric.setTotalTokens(totalTokens);
            metric.setModel(state.requestedModel);

            if (parsed != null) {
                ValidationResult validation = parsed.getValidation();
                if (validation != null) {
                    metric.setErrorCount(validation.getErrors() == null ? 0 : validation.getErrors().size());
                    metric.setWarningCount(validation.getWarnings() == null ? 0 : validation.getWarnings().size());
                    metric.setErrorCodes(codes(validation.getErrors()));
                    metric.setWarningCodes(codes(validation.getWarnings()));
                    metric.setIssuePaths(issuePaths(validation.getErrors(), validation.getWarnings()));
                    // 跨生成稳定的签名（组件类型 + 属性路径）。这是规则挖取的唯一原料：
                    // issuePaths 带元素 id，每次生成都不同，聚不出"哪个属性总错"。
                    metric.setIssueSignatures(IssueSignatures.of(
                            parsed.getSchema(), validation.getErrors(), validation.getWarnings()));
                }
            }
            // 失败样本没有校验结果：errorCount 留 0 但 outcome != success，
            // 聚合时按 outcome 过滤，不会把「没校验」当成「零错误」。

            // promptVersion 在 StreamState 里已有（场景 handler 提供），不必再查注册表
            metric.setPromptVersion(state.promptVersion);
            metric.setLessonIds(state.lessonIds);
            metric.setVariantIds(state.variantIds);
            metric.setLessonSetHash(state.lessonSetHash);
            // 指纹要包含"这次注入了什么"：变体与规则都会改变生成行为。
            // 早期版本只哈希 system.md，于是"注入改了但版本号没变"，
            // 趋势线上混着两种 prompt 却看不出来 —— 那正是趋势不可信的来源之一。
            metric.setFingerprint(fingerprint(state.requestedModel, state.promptVersion,
                    state.sceneCode, contractHash(state.componentCatalog),
                    state.lessonSetHash, state.variantSetHash));
            metric.setCreatedAt(LocalDateTime.now());
            evalGrowthService.record(metric);
        } catch (RuntimeException e) {
            // 埋点是旁路，任何异常都不能影响已经发送成功的结果
            log.warn("生成指标记录失败 scene={}, outcome={}: {}", state.sceneCode, outcome, e.getMessage());
        }
    }

    /**
     * 失败原因只留前 200 字。
     * <p>
     * 上游异常消息偶尔会带上整段响应体，原样落库会把一条几百字节的观测撑成几 KB，
     * 而聚合只用到前半句（错误码 + 摘要）。
     */
    private static String truncateMessage(String message) {
        if (message == null) {
            return null;
        }
        String trimmed = message.trim();
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200) + "…";
    }

    /**
     * 把零错误结果喂回范例池，让 few-shot 语料随使用自然增长。
     * <p>
     * 与埋点并列的旁路：失败只记 debug，不影响已经发给用户的结果。
     * 只报「校验零错误」的页面结果 —— 有错的产物当范例会教坏模型。
     */
    private void recordExemplar(StreamState state, ParsedResult parsed) {
        try {
            if (parsed == null || !Boolean.TRUE.equals(parsed.getValidated())) {
                return;
            }
            ValidationResult validation = parsed.getValidation();
            if (validation == null || (validation.getErrors() != null && !validation.getErrors().isEmpty())) {
                return;
            }
            exemplarReporter.report(state.userPrompt, parsed.getSchema(), state.sceneCode, 0,
                    state.moduleId, state.metricSource);
        } catch (RuntimeException e) {
            log.debug("范例上报跳过 scene={}: {}", state.sceneCode, e.getMessage());
        }
    }

    /**
     * 环境指纹：只有这几项都相同，两次生成的指标才可直接比较。
     * <p>
     * 四项之外还有两项目前**必须**算进去：
     * <ul>
     *   <li>{@code contractHash}：组件契约。不把它算进去会出现一个很坑的假象 ——
     *       修了契约、类型问题真的从 15.85% 降到 5%，但模型 / prompt / 场景都没变，
     *       指纹不变 → 趋势不断线 → 修前修后被混成一个平均值，看起来「修了也没用」。</li>
     *   <li>{@code lessonSetHash} / {@code variantSetHash}：注入内容。这两样会直接改变
     *       生成行为，却都不在 system.md 里，所以 {@code promptVersion} 完全感知不到。
     *       不把它们算进指纹，就等于允许"同一版本号下混着两种不同的 prompt" ——
     *       这正是历史上趋势不可信的原因之一。</li>
     * </ul>
     */
    private static String fingerprint(String model, String promptVersion, String scene,
                                      String contractHash, String lessonSetHash,
                                      String variantSetHash) {
        String raw = (model == null ? "-" : model)
                + "|" + (promptVersion == null ? "-" : promptVersion)
                + "|" + (scene == null ? "-" : scene)
                + "|" + (contractHash == null ? "-" : contractHash)
                + "|" + (lessonSetHash == null ? "-" : lessonSetHash)
                + "|" + (variantSetHash == null ? "-" : variantSetHash);
        return Integer.toHexString(raw.hashCode());
    }

    /**
     * 组件契约指纹 = 实际注入给模型的那份目录内容的哈希。
     * <p>
     * 直接哈希注入内容，而不是维护一个手写的契约版本号：人工版本号一定会忘记 bump，
     * 而目录内容是模型真正看到的东西 —— 契约改了它必然变，契约没改它必然不变。
     */
    private static String contractHash(JsonNode catalog) {
        if (catalog == null || catalog.isNull() || catalog.isEmpty()) {
            return "-";
        }
        return Integer.toHexString(catalog.toString().hashCode());
    }

    /**
     * 变体集合的哈希：内容 + 顺序。
     * <p>
     * 空集合返回 {@code null} 而不是 {@code "-"}：{@code null} 表示"这次没有变体"，
     * 与"有变体但内容为空串"是两件事，指纹里混为一谈会让两种情况画在同一条线上。
     */
    private static String variantHash(java.util.List<String> contents) {
        if (contents == null || contents.isEmpty()) {
            return null;
        }
        return Integer.toHexString(String.join("\n", contents).hashCode());
    }

    private static List<String> codes(List<ValidationIssue> issues) {
        if (issues == null || issues.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> codes = new ArrayList<>();
        for (ValidationIssue issue : issues) {
            if (issue == null || issue.getCode() == null || issue.getCode().isBlank()) {
                continue;
            }
            if (!codes.contains(issue.getCode())) {
                codes.add(issue.getCode());
            }
        }
        return codes;
    }

    /** 单条埋点最多存多少个问题路径；超出截断（埋点是旁路，不值得为它撑大文档） */
    private static final int MAX_ISSUE_PATHS = 20;

    /**
     * 把校验问题压成「码 + 属性路径」，用于事后定位「哪个组件的哪个属性总出错」。
     * <p>
     * 只留 {@code PROP_TYPE} / {@code UNKNOWN_PROP} 这两类**能落到具体属性**的码 ——
     * 其余（结构、引用、绑定）的 path 指向元素或整个 schema，聚合出来没有行动价值。
     */
    private static List<String> issuePaths(List<ValidationIssue> errors, List<ValidationIssue> warnings) {
        List<String> paths = new ArrayList<>();
        for (List<ValidationIssue> group : Arrays.asList(errors, warnings)) {
            if (group == null) {
                continue;
            }
            for (ValidationIssue issue : group) {
                if (issue == null || issue.getCode() == null || issue.getPath() == null) {
                    continue;
                }
                if (!"PROP_TYPE".equals(issue.getCode()) && !"UNKNOWN_PROP".equals(issue.getCode())) {
                    continue;
                }
                String item = issue.getCode() + " " + issue.getPath();
                if (!paths.contains(item) && paths.size() < MAX_ISSUE_PATHS) {
                    paths.add(item);
                }
            }
        }
        return paths;
    }

    /** 兜底释放时用：从已收到的内容重新估算 token，避免依赖可能还没算出来的局部变量 */
    private int currentTokens(StreamState state) {
        try {
            return usage(state, state.content.toString(), state.reasoning.toString()).totalTokens();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private void startHeartbeat(StreamState state) {
        int seconds = Math.max(5, properties.getLimits().getHeartbeatSeconds());
        try {
            state.heartbeat = aiHeartbeatScheduler.scheduleAtFixedRate(() -> {
                try {
                    heartbeatTick(state);
                } catch (Exception e) {
                    // 定时任务抛异常会取消后续执行：这里兜住，心跳与锁续期必须一直活着
                    log.warn("AI 流心跳异常 conversationId={}: {}", state.conversationId, e.getMessage());
                }
            }, seconds, seconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("AI 心跳调度启动失败，流继续执行: {}", e.getMessage());
        }
    }

    private void heartbeatTick(StreamState state) {
        if (state.finalized.get()) {
            ScheduledFuture<?> heartbeat = state.heartbeat;
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
            return;
        }
        // 锁 TTL 只需覆盖两次心跳之间；进程 / 线程卡死后由 TTL 自然释放，不会长期挡住同一用户
        quotaService.renew(state.ticket);
        if (!state.writer.ping() && !state.finalized.get()) {
            abort(state);
        }
    }

    private void cancelHeartbeat(StreamState state) {
        ScheduledFuture<?> heartbeat = state.heartbeat;
        if (heartbeat != null) {
            heartbeat.cancel(false);
        }
    }

    private void disposeUpstream(StreamState state) {
        Disposable disposable = state.disposable;
        if (disposable != null && !disposable.isDisposed()) {
            try {
                disposable.dispose();
            } catch (Exception ignored) {
                // ignore
            }
        }
    }

    private void registerCallbacks(SseEmitter emitter, StreamState state) {
        emitter.onCompletion(() -> abort(state));
        emitter.onError(throwable -> abort(state));
        emitter.onTimeout(() -> abort(state));
    }

    private void ensureConfigured() {
        if (!properties.isEnabled()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "AI 功能已禁用");
        }
        if (!StringUtils.hasText(properties.getProvider().getApiKey())) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "AI 服务未配置密钥");
        }
    }

    private boolean isConfigured() {
        return properties.isEnabled() && StringUtils.hasText(properties.getProvider().getApiKey());
    }

    private AiProperties.SceneOptions optionsFor(AiSceneHandler scene) {
        AiProperties.SceneOptions options = properties.getScenes().get(scene.code());
        if (options == null) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "AI 场景未配置: " + scene.code());
        }
        return options;
    }

    private String modelOf(AiProperties.SceneOptions options) {
        return StringUtils.hasText(options.getModel())
                ? options.getModel() : properties.getModels().effectiveDefaultModel();
    }

    private Duration streamTimeout() {
        Duration value = properties.getProvider().getStreamTimeout();
        return value != null ? value : Duration.ofMinutes(3);
    }

    private Duration idleTimeout() {
        Duration value = properties.getProvider().getIdleTimeout();
        return value != null ? value : Duration.ofSeconds(60);
    }

    private long durationToMillis(Duration value) {
        return value != null ? value.toMillis() : 0L;
    }

    private static class StreamState {
        private Long userId;
        private String conversationId;
        private String userMessageId;
        private String messageId;
        private String sceneCode;
        private String pageId;
        private String selectedElementId;
        /** 本轮用户原文：范例入库要按它做检索键，所以必须留到 finalize 之后 */
        private String userPrompt;
        /** 模块 id：范例带上模块后，检索时同模块范例会被加权 */
        private Long moduleId;
        private AiSceneHandler scene;
        private AiProperties.SceneOptions options;
        private String requestedModel;
        private String promptVersion;
        /**
         * 观测来源（{@code user} / {@code eval}）与评测 runId。
         * <p>
         * **必须在请求线程就捕获**：生成跑在 {@code Schedulers.boundedElastic()} 上，
         * 收尾（finalize）已经在另一个线程，那时读 {@code EvalContext} 的 ThreadLocal 只会拿到 null。
         * 这也是为什么它俩和别的状态字段一样，显式存进 StreamState 而不是现场再读。
         */
        private String metricSource = com.free.ai.model.document.AiGenMetric.SOURCE_USER;
        private String evalRunId;
        /** 上游（Agent）追踪 id，同样必须在请求线程捕获，收尾线程读不到 ThreadLocal */
        private String traceId;
        /**
         * 本轮注入的知识引用数 / 范例命中数。
         * <p>
         * 记录时点必须在**生成开始前**：这两个值决定了"这条样本属于哪个对照组的"，
         * 收尾时再算已经拿不到当时的 context 了。
         */
        private int citationCount;
        private int exemplarHitCount;
        private int referencePageCount;
        /**
         * 本轮实际注入的规则 id 与内容哈希。
         * <p>
         * 必须在**生成开始前**定下来：收尾时 context 已被改写，再数就数不准
         * （与 citationCount 同一个道理）。{@code lessonSetHash} 还要写进指纹 ——
         * 注入内容变了，两天的指标就不能直接比。
         */
        private List<String> lessonIds = List.of();
        /**
         * 本轮实际注入的变体 id。
         * <p>
         * 为什么必须落库：变体的有效性以前只能靠 A/B 那 3 条题判断，样本太小；
         * A/B 已移除，现在只能和规则一样按「注入组 vs 基线组」的大样本对比。
         * 没有这一列，这条通道就完全无法度量。
         */
        private List<String> variantIds = List.of();
        private String lessonSetHash;
        private String variantSetHash;
        private String lessonsMode;
        private int contextBytes;
        private int inputSchemaBytes;
        private SseEventWriter writer;
        private DeltaPacer deltaPacer;
        private QuotaService.QuotaTicket ticket;
        /** 请求进入时间：用于 latencyMs / 事件里的耗时（包含准备阶段） */
        private long startedAt;
        /** LLM 请求开始时间：修复预算按它计算 */
        private long llmStartedAt;
        private List<String> enrichWarnings = List.of();
        private JsonNode platformResources;
        private JsonNode referencePages;
        private JsonNode componentCatalog;
        private List<com.free.ai.client.chat.ChatMessage> requestMessages;

        private final AtomicBoolean finalized = new AtomicBoolean(false);
        private final AtomicBoolean released = new AtomicBoolean(false);
        /** 观测点只落一条的闸门，见 recordGrowthMetric */
        private final AtomicBoolean metricRecorded = new AtomicBoolean(false);
        private final StringBuilder content = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private volatile String finishReason;
        private volatile String upstreamModel;
        private volatile boolean upstreamCompleted;
        private volatile ChatChunk.Usage usage;
        private volatile Disposable disposable;
        private volatile ScheduledFuture<?> heartbeat;
        private int repairRounds;
        private int parseRepairRounds;
        private long repairPromptTokens;
        private long repairCompletionTokens;
    }
}

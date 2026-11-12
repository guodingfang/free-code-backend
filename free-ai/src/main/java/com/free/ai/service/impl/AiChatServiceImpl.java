package com.free.ai.service.impl;
import com.free.ai.service.StructuredWarnings;
import com.free.ai.service.ResultParser;
import com.free.ai.service.ParsedResult;
import com.free.ai.service.SseEventWriter;
import com.free.ai.service.DeltaPacer;
import com.free.ai.service.AiChatService;
import com.free.ai.service.ConversationService;
import com.free.ai.service.QuotaService;
import com.free.ai.service.PageRepairService;
import com.free.ai.service.PageParseRepairService;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.chat.ChatChunk;
import com.free.ai.client.chat.ChatProvider;
import com.free.ai.client.chat.ChatRequest;
import com.free.ai.client.chat.MappedError;
import com.free.ai.client.chat.UpstreamErrorMapper;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiConversationDoc;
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
import com.free.ai.semantic.SemanticContextEnricher;
import com.free.ai.support.AiJson;
import com.free.ai.validation.PageSchemaValidator;
import com.free.ai.validation.ValidationResult;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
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

    private final AiProperties properties;
    private final SceneRegistry sceneRegistry;
    private final HistoryBuilder historyBuilder;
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
    private final PlatformResourceCatalog platformResourceCatalog;
    private final ComponentCatalogEnricher componentCatalogEnricher;
    private final ComponentCatalogProvider componentCatalogProvider;
    private final ReferencePageClient referencePageClient;
    private final BindingNormalizer bindingNormalizer;
    private final SchemaTreeNormalizer schemaTreeNormalizer;
    private final PageStyleNormalizer pageStyleNormalizer;
    private final ComponentStyleNormalizer componentStyleNormalizer;
    private final ScheduledExecutorService aiHeartbeatScheduler;
    private final Semaphore aiStreamSemaphore;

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
        ensureConfigured();

        AiSceneHandler scene = sceneRegistry.get(dto.getScene());
        AiProperties.SceneOptions options = optionsFor(scene);
        String requestedModel = modelOf(options);
        String promptVersion = scene.promptVersion();
        ContextInfo contextInfo = validateContext(dto, scene);
        String pageId = resolvePageId(dto);

        // 会话归属/场景校验放在配额之前，避免为非法请求占用用户额度
        AiConversationDoc conversation = null;
        if (StringUtils.hasText(dto.getConversationId())) {
            conversation = conversationService.getOwned(dto.getConversationId(), userId);
            if (!scene.code().equals(conversation.getScene())
                    && !compatibleScene(scene.code(), conversation.getScene())) {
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
                PlatformResourceCatalog.CatalogResult catalog =
                        platformResourceCatalog.build(dto.getMessage(), moduleIdOf(dto));
                platformResources = catalog.payload();
                if (platformResources != null && !platformResources.isEmpty()) {
                    dto.getContext().getExtra().put("platformResources", platformResources);
                }
                enrichWarnings.addAll(catalog.warnings());
                fillAndEnrichComponentCatalog(dto);
                referencePages = referencePageClient.fetch(dto.getMessage(), moduleIdOf(dto), 3);
                if (referencePages != null && !referencePages.isEmpty()) {
                    dto.getContext().getExtra().put("referencePages", referencePages);
                }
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

            userMessage = buildUserMessage(conversationRef, dto, scene, userId, requestedModel, promptVersion);
            conversationService.saveMessage(userMessage);
        } catch (RuntimeException e) {
            if (ticket != null) {
                quotaService.release(ticket);
            }
            aiStreamSemaphore.release();
            throw e;
        }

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
        state.assistantMessageId = new ObjectId().toHexString();
        state.sceneCode = scene.code();
        state.pageId = pageId != null ? pageId : conversationRef.getPageId();
        state.selectedElementId = dto.getContext().getSelectedElementId();
        state.scene = scene;
        state.options = options;
        state.requestedModel = requestedModel;
        state.promptVersion = promptVersion;
        state.contextBytes = contextInfo.contextBytes();
        state.inputSchemaBytes = contextInfo.schemaBytes();
        state.writer = writer;
        state.ticket = ticket;
        state.startedAt = System.currentTimeMillis();
        state.enrichWarnings = enrichWarnings;
        state.platformResources = platformResources;
        state.referencePages = referencePages;
        state.componentCatalog = dto.getContext() == null ? null : dto.getContext().getComponentCatalog();
        state.requestMessages = messages;
        AiProperties.Stream streamOptions = properties.getStream();
        state.deltaPacer = streamOptions.isThrottleEnabled()
                ? new DeltaPacer(streamOptions.getChunkChars(), streamOptions.getInterval(),
                        streamOptions.getMaxExtraDelay(), streamOptions.getMaxBufferChars(),
                        writer::delta, writer::isClosed)
                : null;

        registerCallbacks(emitter, state);
        if (!writer.event("meta", metaPayload(state))) {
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
        UsageNumbers usage = usageNumbers(state, content, reasoning);

        // take(streamTimeout()) 正常完成时上游其实还没结束：按前端契约发 error（retryable=true），
        // 不再用 done + truncated 表示总超时。
        if (!state.upstreamCompleted) {
            state.finishReason = "timeout";
            String message = "AI 生成超时（超过 " + streamTimeout().toSeconds() + " 秒），请重试";
            persistTerminal(state, "failed", 1200, message, true, usage);
            sendError(state, 1200, message, true, StringUtils.hasText(content));
            state.writer.complete();
            release(state, usage.totalTokens);
            disposeUpstream(state);
            log.warn("AI 流总超时 conversationId={}, scene={}, partialChars={}, tokens={}",
                    state.conversationId, state.sceneCode, content.length(), usage.totalTokens);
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
            release(state, usage.totalTokens);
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
                    pageParseRepairService.repair(content, parsed.getWarnings(), state.requestMessages);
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
            truncatedMessage = tokenLimitMessage(state);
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
        usage = usageNumbers(state, content, reasoning);

        LocalDateTime now = LocalDateTime.now();
        AiMessageDoc assistant = buildAssistantDoc(
                state, "final", content, parsed, usage, truncated, null, null, now);
        boolean saved = saveAssistant(assistant);
        if (!saved) {
            parsed.getWarnings().add("会话记录保存失败，刷新后可能看不到本次结果");
        }

        long durationMs = System.currentTimeMillis() - state.startedAt;
        boolean sent = state.writer.event("done", donePayload(state, content, parsed, usage,
                truncated, truncatedMessage, durationMs));
        state.writer.complete();
        release(state, usage.totalTokens);

        if (sent) {
            log.info("AI 流完成 conversationId={}, scene={}, model={}, tokens={}, durationMs={}, resultType={}, saved={}",
                    state.conversationId, state.sceneCode, state.requestedModel,
                    usage.totalTokens, durationMs, parsed.getType(), saved);
        } else {
            log.info("AI 流完成但客户端已断开 conversationId={}, scene={}, tokens={}, saved={}",
                    state.conversationId, state.sceneCode, usage.totalTokens, saved);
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
        long elapsed = System.currentTimeMillis() - state.startedAt;
        long budget = streamTimeout().toMillis();
        double ratio = Math.max(0.1, Math.min(0.95, config.getRepairBudgetRatio()));
        boolean budgetLeft = elapsed < (long) (budget * ratio);

        if (!truncated && !result.getErrors().isEmpty() && rounds < maxRounds && budgetLeft) {
            PageRepairService.RepairOutcome outcome =
                    pageRepairService.repair(parsed.getSchema(), result,
                            state.platformResources, state.referencePages);
            if (outcome != null && outcome.parsed() != null && outcome.parsed().isParseOk()
                    && outcome.parsed().getSchema() != null && outcome.parsed().getSchema().isObject()) {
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
                repaired.getWarnings().add("已自动修复 1 轮，请复核修改内容");
                state.repairPromptTokens += outcome.promptTokens();
                state.repairCompletionTokens += outcome.completionTokens();
                parsed = repaired;
                content = repaired.getRawContent() != null ? repaired.getRawContent() : content;
                rounds = 1;
                result = safeValidate(parsed);
                log.info("页面校验自动修复完成 conversationId={}, scene={}, validated={}, errors={}, warnings={}",
                        state.conversationId, state.sceneCode, result.isValidated(),
                        result.getErrors() == null ? 0 : result.getErrors().size(),
                        result.getWarnings() == null ? 0 : result.getWarnings().size());
            }
        }

        parsed.setValidated(result.isValidated());
        parsed.setValidation(result);
        return new ValidationOutcome(content, parsed, rounds);
    }

    private boolean parseRepairBudgetLeft(StreamState state) {
        AiProperties.Validation config = properties.getValidation();
        double ratio = config == null ? 0.7 : Math.max(0.1, Math.min(0.95,
                config.getRepairBudgetRatio()));
        long elapsed = System.currentTimeMillis() - state.startedAt;
        return elapsed < (long) (streamTimeout().toMillis() * ratio);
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
        UsageNumbers usage = usageNumbers(state, content, reasoning);
        MappedError mapped = errorMapper.map(throwable);

        persistTerminal(state, "failed", mapped.code(), mapped.message(),
                "length".equals(state.finishReason), usage);
        boolean partial = StringUtils.hasText(content);
        sendError(state, mapped.code(), mapped.message(), mapped.retryable(), partial);
        state.writer.complete();
        release(state, usage.totalTokens);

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
            UsageNumbers usage = usageNumbers(state, content, reasoning);
            persistTerminal(state, "cancelled", null, null,
                    "length".equals(state.finishReason), usage);
            state.writer.complete();

            log.info("AI 流被中断 conversationId={}, scene={}, partialChars={}, tokens={}",
                    state.conversationId, state.sceneCode, content.length(), usage.totalTokens);
        } catch (RuntimeException e) {
            log.error("AI 流中断收尾异常 conversationId={}, scene={}", state.conversationId, state.sceneCode, e);
            state.writer.complete();
        } finally {
            release(state, currentTokens(state));
        }
    }

    private void persistTerminal(StreamState state, String status, Integer errorCode,
                                 String errorMessage, boolean truncated, UsageNumbers usage) {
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
                                           ParsedResult parsed, UsageNumbers usage, boolean truncated,
                                           Integer errorCode, String errorMessage, LocalDateTime completedAt) {
        AiMessageDoc doc = new AiMessageDoc();
        doc.setId(state.assistantMessageId);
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
        doc.setPromptTokens(usage.promptTokens);
        doc.setCompletionTokens(usage.completionTokens);
        doc.setTotalTokens(usage.totalTokens);
        doc.setUsageEstimated(usage.estimated);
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

    private AiMessageDoc buildUserMessage(AiConversationDoc conversation, ChatStreamDTO dto,
                                          AiSceneHandler scene, Long userId,
                                          String requestedModel, String promptVersion) {
        AiMessageDoc message = new AiMessageDoc();
        message.setId(new ObjectId().toHexString());
        message.setConversationId(conversation.getId());
        message.setUserId(String.valueOf(userId));
        message.setRole("user");
        message.setScene(scene.code());
        message.setContent(dto.getMessage());
        message.setStatus("final");
        message.setModel(requestedModel);
        message.setPromptVersion(promptVersion);
        message.setCreatedAt(LocalDateTime.now());
        return message;
    }

    private Map<String, Object> metaPayload(StreamState state) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("conversationId", state.conversationId);
        meta.put("userMessageId", state.userMessageId);
        meta.put("assistantMessageId", state.assistantMessageId);
        meta.put("scene", state.sceneCode);
        meta.put("model", state.requestedModel);
        meta.put("promptVersion", state.promptVersion);
        meta.put("startedAt", Instant.ofEpochMilli(state.startedAt).toString());
        meta.put("resultTrusted", false);
        return meta;
    }

    private Map<String, Object> donePayload(StreamState state, String content, ParsedResult parsed,
                                            UsageNumbers usage, boolean truncated,
                                            String truncatedMessage, long durationMs) {
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("conversationId", state.conversationId);
        done.put("messageId", state.assistantMessageId);
        done.put("finishReason", state.finishReason != null ? state.finishReason : "stop");
        done.put("content", content);
        ObjectNode result = parsed.toJson(aiJson);
        result.put("repairRounds", state.repairRounds);
        result.put("parseRepairRounds", state.parseRepairRounds);
        result.set("structuredWarnings",
                StructuredWarnings.build(aiJson.mapper().getNodeFactory(), parsed.getWarnings()));
        done.put("result", result);
        done.put("usage", usagePayload(usage));
        done.put("durationMs", durationMs);
        done.put("truncated", truncated);
        // 截断时给前端一句可直接展示的提示；未截断为 null
        done.put("truncatedMessage", truncatedMessage);
        done.put("reasoningChars", state.reasoning.length());
        done.put("model", state.requestedModel);
        done.put("upstreamModel", state.upstreamModel);
        return done;
    }

    /** 输出被 max_tokens 截断时给用户的提示文案（前端可直接展示） */
    private String tokenLimitMessage(StreamState state) {
        return "AI 输出达到长度上限（max_tokens=" + state.options.getMaxTokens()
                + "），结果可能不完整；请缩小需求范围或分步生成后重试";
    }

    private void sendError(StreamState state, int code, String message, boolean retryable, boolean partial) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        error.put("retryable", retryable);
        error.put("conversationId", state.conversationId);
        error.put("assistantMessageId", state.assistantMessageId);
        error.put("partial", partial);
        state.writer.event("error", error);
    }

    private Map<String, Object> usagePayload(UsageNumbers usage) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("promptTokens", usage.promptTokens);
        map.put("completionTokens", usage.completionTokens);
        map.put("totalTokens", usage.totalTokens);
        map.put("estimated", usage.estimated);
        return map;
    }

    private UsageNumbers usageNumbers(StreamState state, String content, String reasoning) {
        ChatChunk.Usage usage = state.usage;
        int prompt = usage != null && usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
        int completion = usage != null && usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;
        int repairTotal = (int) Math.min(Integer.MAX_VALUE,
                state.repairPromptTokens + state.repairCompletionTokens);
        prompt += (int) Math.min(Integer.MAX_VALUE, state.repairPromptTokens);
        completion += (int) Math.min(Integer.MAX_VALUE, state.repairCompletionTokens);
        boolean estimated = usage == null || usage.getTotalTokens() == null;
        int total;
        if (usage != null && usage.getTotalTokens() != null) {
            total = usage.getTotalTokens() + repairTotal;
        } else if (prompt + completion > 0) {
            total = prompt + completion;
        } else {
            int chars = (content == null ? 0 : content.length()) + (reasoning == null ? 0 : reasoning.length());
            total = chars <= 0 ? 0 : Math.max(1, (chars + 1) / 2);
        }
        if (total < prompt + completion) {
            total = prompt + completion;
        }
        return new UsageNumbers(prompt, completion, total, estimated);
    }

    private void release(StreamState state, int totalTokens) {
        if (!state.released.compareAndSet(false, true)) {
            return;
        }
        quotaService.addTokens(state.ticket, totalTokens);
        quotaService.release(state.ticket);
        aiStreamSemaphore.release();
    }

    /** 兜底释放时用：从已收到的内容重新估算 token，避免依赖可能还没算出来的局部变量 */
    private int currentTokens(StreamState state) {
        try {
            return usageNumbers(state, state.content.toString(), state.reasoning.toString()).totalTokens;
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

    private ContextInfo validateContext(ChatStreamDTO dto, AiSceneHandler scene) {
        JsonNode schema = dto.getContext().getPageSchema();
        if (scene.requiresPageSchema() && (schema == null || schema.isNull() || !schema.isObject())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "context.pageSchema 必须是 JSON 对象");
        }
        int maxInputChars = properties.getLimits().getMaxInputChars();
        if (maxInputChars > 0 && dto.getMessage().length() > maxInputChars) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "message 超过长度上限");
        }
        byte[] contextBytes = aiJson.writeBytes(dto.getContext());
        if (contextBytes.length > properties.getLimits().getMaxContextBytes()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "上下文超过 " + properties.getLimits().getMaxContextBytes() + " 字节上限");
        }
        int schemaBytes = schema != null && schema.isObject() ? aiJson.writeBytes(schema).length : 0;
        return new ContextInfo(contextBytes.length, schemaBytes);
    }

    /** 补齐组件目录，并注入真实 prop 名 / 可绑定字段；失败不影响生成 */
    private void fillAndEnrichComponentCatalog(ChatStreamDTO dto) {
        if (dto.getContext() == null) {
            return;
        }
        JsonNode catalog = dto.getContext().getComponentCatalog();
        if (catalog == null || catalog.isNull() || catalog.isEmpty()) {
            try {
                JsonNode fetched = componentCatalogProvider.fetchCatalog();
                if (fetched != null && !fetched.isEmpty()) {
                    dto.getContext().setComponentCatalog(fetched);
                    catalog = fetched;
                }
            } catch (RuntimeException e) {
                log.debug("组件目录补齐失败，跳过 prop 注入: {}", e.getMessage());
                return;
            }
        }
        componentCatalogEnricher.enrich(catalog);
    }

    /** 从 context.extra 或 pageSchema 上取 moduleId，用于筛选指标 / 资源目录 */
    private Long moduleIdOf(ChatStreamDTO dto) {
        if (dto.getContext() == null) {
            return null;
        }
        Long fromExtra = parseLong(dto.getContext().getExtra().get("moduleId"));
        if (fromExtra != null) {
            return fromExtra;
        }
        JsonNode schema = dto.getContext().getPageSchema();
        return schema != null && schema.isObject() ? parseLong(schema.get("moduleId")) : null;
    }

    private Long parseLong(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        if (node.isTextual()) {
            try {
                return Long.parseLong(node.asText().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private String resolvePageId(ChatStreamDTO dto) {
        if (StringUtils.hasText(dto.getPageId())) {
            return dto.getPageId().trim();
        }
        JsonNode schema = dto.getContext().getPageSchema();
        if (schema == null || !schema.isObject()) {
            return null;
        }
        JsonNode pageId = schema.get("pageId");
        if (pageId == null || pageId.isNull()) {
            return null;
        }
        return pageId.isTextual() || pageId.isNumber() ? pageId.asText() : null;
    }

    /**
     * 允许从已有页面会话继续「按规划生成」：规划接口本身不新建会话，
     * 前端通常复用同一个 page_generate 会话。
     */
    private boolean compatibleScene(String requested, String existing) {
        return "page_generate_from_plan".equals(requested)
                && ("page_plan".equals(existing) || "page_generate".equals(existing));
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

    private record ContextInfo(int contextBytes, int schemaBytes) {
    }

    private record UsageNumbers(int promptTokens, int completionTokens, int totalTokens, boolean estimated) {
    }

    private static class StreamState {
        private Long userId;
        private String conversationId;
        private String userMessageId;
        private String assistantMessageId;
        private String sceneCode;
        private String pageId;
        private String selectedElementId;
        private AiSceneHandler scene;
        private AiProperties.SceneOptions options;
        private String requestedModel;
        private String promptVersion;
        private int contextBytes;
        private int inputSchemaBytes;
        private SseEventWriter writer;
        private DeltaPacer deltaPacer;
        private QuotaService.QuotaTicket ticket;
        private long startedAt;
        private List<String> enrichWarnings = List.of();
        private JsonNode platformResources;
        private JsonNode referencePages;
        private JsonNode componentCatalog;
        private List<com.free.ai.client.chat.ChatMessage> requestMessages;

        private final AtomicBoolean finalized = new AtomicBoolean(false);
        private final AtomicBoolean released = new AtomicBoolean(false);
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

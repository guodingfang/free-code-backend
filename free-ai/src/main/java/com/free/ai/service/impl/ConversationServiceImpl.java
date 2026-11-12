package com.free.ai.service.impl;
import com.free.ai.service.ConversationService;

import com.free.ai.model.document.AiConversationDoc;
import com.free.ai.model.document.AiMessageDoc;
import com.free.ai.model.dto.ConversationListDTO;
import com.free.ai.model.vo.ConversationDetailVO;
import com.free.ai.model.vo.ConversationVO;
import com.free.ai.model.vo.MessageVO;
import com.free.ai.repository.AiConversationRepository;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ConversationServiceImpl implements ConversationService {

    private static final int DETAIL_LIMIT = 200;
    private static final int PREVIEW_LENGTH = 100;

    private final MongoTemplate mongoTemplate;
    private final AiConversationRepository conversationRepository;

    public AiConversationDoc create(Long userId, String scene, String pageId, String firstMessage) {
        LocalDateTime now = LocalDateTime.now();
        AiConversationDoc doc = new AiConversationDoc();
        doc.setId(new ObjectId().toHexString());
        doc.setUserId(String.valueOf(userId));
        doc.setTitle(titleOf(firstMessage));
        doc.setScene(scene);
        doc.setPageId(pageId);
        doc.setLastMessagePreview(doc.getTitle());
        doc.setMessageCount(0);
        doc.setPromptTokens(0L);
        doc.setCompletionTokens(0L);
        doc.setTotalTokens(0L);
        doc.setDeleted(0);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        doc.setLastMessageAt(now);
        mongoTemplate.insert(doc);
        return doc;
    }

    public AiConversationDoc getOwned(String id, Long userId) {
        return conversationRepository.findByIdAndUserIdAndDeleted(id, String.valueOf(userId), 0)
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "会话不存在"));
    }

    public PageResult<ConversationVO> list(Long userId, ConversationListDTO dto) {
        int page = dto.getPage() == null || dto.getPage() < 1 ? 1 : dto.getPage();
        int pageSize = dto.getPageSize() == null ? 20 : Math.max(1, Math.min(100, dto.getPageSize()));

        Criteria criteria = Criteria.where("userId").is(String.valueOf(userId)).and("deleted").is(0);
        if (StringUtils.hasText(dto.getScene())) {
            criteria = criteria.and("scene").is(dto.getScene());
        }
        if (StringUtils.hasText(dto.getPageId())) {
            criteria = criteria.and("pageId").is(dto.getPageId());
        }

        long total = mongoTemplate.count(new Query(criteria), AiConversationDoc.class);
        Query query = new Query(criteria)
                .with(Sort.by(Sort.Direction.DESC, "lastMessageAt", "_id"))
                .skip((long) (page - 1) * pageSize)
                .limit(pageSize);
        List<ConversationVO> list = mongoTemplate.find(query, AiConversationDoc.class)
                .stream()
                .map(this::toVO)
                .toList();
        return PageResult.of(list, total);
    }

    public ConversationDetailVO detail(String id, Long userId) {
        AiConversationDoc conversation = getOwned(id, userId);
        Query query = new Query(Criteria.where("conversationId").is(id)
                .and("userId").is(String.valueOf(userId)))
                // 先按倒序取「最近」的 201 条，再反转成时间正序；否则长会话只能看到最早的 200 条
                .with(Sort.by(Sort.Direction.DESC, "createdAt", "_id"))
                .limit(DETAIL_LIMIT + 1);
        List<AiMessageDoc> docs = mongoTemplate.find(query, AiMessageDoc.class);
        boolean hasMore = docs.size() > DETAIL_LIMIT;
        List<AiMessageDoc> page = new ArrayList<>(hasMore ? docs.subList(0, DETAIL_LIMIT) : docs);
        Collections.reverse(page);
        List<MessageVO> messages = page.stream().map(this::toMessageVO).toList();
        return ConversationDetailVO.builder()
                .conversation(toVO(conversation))
                .messages(messages)
                .hasMore(hasMore)
                .build();
    }

    public List<AiMessageDoc> recentMessages(String conversationId, Long userId, int limit) {
        if (limit <= 0) {
            return Collections.emptyList();
        }
        Query query = new Query(Criteria.where("conversationId").is(conversationId)
                .and("userId").is(String.valueOf(userId)))
                .with(Sort.by(Sort.Direction.DESC, "createdAt", "_id"))
                .limit(limit);
        List<AiMessageDoc> docs = new ArrayList<>(mongoTemplate.find(query, AiMessageDoc.class));
        Collections.reverse(docs);
        return docs;
    }

    public void rename(String id, Long userId, String title) {
        AiConversationDoc conversation = getOwned(id, userId);
        conversation.setTitle(title.trim());
        conversation.setUpdatedAt(LocalDateTime.now());
        mongoTemplate.save(conversation);
    }

    public void delete(String id, Long userId) {
        AiConversationDoc conversation = getOwned(id, userId);
        LocalDateTime now = LocalDateTime.now();
        conversation.setDeleted(1);
        conversation.setDeletedAt(now);
        conversation.setUpdatedAt(now);
        mongoTemplate.save(conversation);
    }

    public void updatePageId(String id, Long userId, String pageId) {
        if (!StringUtils.hasText(pageId)) {
            return;
        }
        mongoTemplate.updateFirst(
                Query.query(Criteria.where("_id").is(id).and("userId").is(String.valueOf(userId))),
                new Update().set("pageId", pageId).set("updatedAt", LocalDateTime.now()),
                AiConversationDoc.class);
    }

    /**
     * 保存消息并原子更新会话统计。失败由调用方决定是否影响主流程。
     */
    public void saveMessage(AiMessageDoc message) {
        if (message.getCreatedAt() == null) {
            message.setCreatedAt(LocalDateTime.now());
        }
        mongoTemplate.save(message);

        LocalDateTime now = LocalDateTime.now();
        Update update = new Update()
                .inc("messageCount", 1)
                .set("lastMessageAt", now)
                .set("updatedAt", now)
                .set("lastMessagePreview", previewOf(message));
        if (message.getPromptTokens() != null || message.getCompletionTokens() != null
                || message.getTotalTokens() != null) {
            update.inc("promptTokens", nvl(message.getPromptTokens()))
                    .inc("completionTokens", nvl(message.getCompletionTokens()))
                    .inc("totalTokens", nvl(message.getTotalTokens()));
        }
        mongoTemplate.updateFirst(
                Query.query(Criteria.where("_id").is(message.getConversationId())
                        .and("userId").is(message.getUserId())
                        .and("deleted").is(0)),
                update,
                AiConversationDoc.class);
    }

    private ConversationVO toVO(AiConversationDoc doc) {
        return ConversationVO.builder()
                .id(doc.getId())
                .title(doc.getTitle())
                .scene(doc.getScene())
                .pageId(doc.getPageId())
                .lastMessagePreview(doc.getLastMessagePreview())
                .messageCount(nvl(doc.getMessageCount()))
                .promptTokens(nvl(doc.getPromptTokens()))
                .completionTokens(nvl(doc.getCompletionTokens()))
                .totalTokens(nvl(doc.getTotalTokens()))
                .createdAt(doc.getCreatedAt())
                .updatedAt(doc.getUpdatedAt())
                .lastMessageAt(doc.getLastMessageAt())
                .build();
    }

    private MessageVO toMessageVO(AiMessageDoc doc) {
        return MessageVO.builder()
                .id(doc.getId())
                .role(doc.getRole())
                .scene(doc.getScene())
                .content(doc.getContent())
                .explanation(doc.getExplanation())
                .status(doc.getStatus())
                .model(doc.getModel())
                .upstreamModel(doc.getUpstreamModel())
                .promptVersion(doc.getPromptVersion())
                .finishReason(doc.getFinishReason())
                .promptTokens(nvl(doc.getPromptTokens()))
                .completionTokens(nvl(doc.getCompletionTokens()))
                .totalTokens(nvl(doc.getTotalTokens()))
                .usageEstimated(Boolean.TRUE.equals(doc.getUsageEstimated()))
                .schemaHash(doc.getSchemaHash())
                .resultSchemaBytes(nvl(doc.getResultSchemaBytes()))
                .resultType(doc.getResultType())
                .truncated(Boolean.TRUE.equals(doc.getTruncated()))
                .reasoningChars(nvl(doc.getReasoningChars()))
                .errorCode(doc.getErrorCode())
                .errorMessage(doc.getErrorMessage())
                .createdAt(doc.getCreatedAt())
                .completedAt(doc.getCompletedAt())
                .build();
    }

    private String titleOf(String message) {
        String text = message == null ? "" : message.replaceAll("\\s+", " ").trim();
        if (text.isEmpty()) {
            return "新会话";
        }
        return text.length() > 30 ? text.substring(0, 30) : text;
    }

    private String previewOf(AiMessageDoc message) {
        String text;
        if ("assistant".equals(message.getRole())) {
            if (StringUtils.hasText(message.getExplanation())) {
                text = message.getExplanation();
            } else if (StringUtils.hasText(message.getErrorMessage())) {
                text = message.getErrorMessage();
            } else if (StringUtils.hasText(message.getContent())
                    && !message.getContent().trim().startsWith("{")
                    && !message.getContent().trim().startsWith("[")) {
                text = message.getContent();
            } else {
                text = "AI 已返回页面 JSON";
            }
        } else {
            text = message.getContent();
        }
        if (!StringUtils.hasText(text)) {
            return "";
        }
        text = text.replaceAll("\\s+", " ").trim();
        return text.length() > PREVIEW_LENGTH ? text.substring(0, PREVIEW_LENGTH) : text;
    }

    private int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private long nvl(Long value) {
        return value == null ? 0L : value;
    }
}
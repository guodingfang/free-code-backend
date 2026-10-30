package com.free.ai.controller;

import com.free.ai.model.dto.ConversationListDTO;
import com.free.ai.model.dto.IdStringDTO;
import com.free.ai.model.dto.RenameConversationDTO;
import com.free.ai.model.vo.ConversationDetailVO;
import com.free.ai.model.vo.ConversationVO;
import com.free.ai.service.ConversationService;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "AI 会话", description = "AI 会话历史的分页、详情、改名与删除")
@RestController
@RequestMapping("/api/ai/conversations")
@RequiredArgsConstructor
public class AiConversationController {

    private final ConversationService conversationService;

    @Operation(summary = "会话列表", description = "当前登录用户的会话，按最后消息时间倒序")
    @PostMapping("/list")
    public R<PageResult<ConversationVO>> list(@RequestBody(required = false) ConversationListDTO dto) {
        return R.ok(conversationService.list(currentUserId(), dto == null ? new ConversationListDTO() : dto));
    }

    @Operation(summary = "会话详情", description = "返回会话与最近 200 条消息；hasMore 表示是否还有更早消息")
    @GetMapping("/detail")
    public R<ConversationDetailVO> detail(@RequestParam String id) {
        return R.ok(conversationService.detail(id, currentUserId()));
    }

    @Operation(summary = "会话改名", description = "标题最长 100 字符")
    @PostMapping("/rename")
    public R<Void> rename(@Valid @RequestBody RenameConversationDTO dto) {
        conversationService.rename(dto.getId(), currentUserId(), dto.getTitle());
        return R.ok();
    }

    @Operation(summary = "删除会话", description = "软删除会话，消息保留但不再可访问")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdStringDTO dto) {
        conversationService.delete(dto.getId(), currentUserId());
        return R.ok();
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "未认证");
        }
        return userId;
    }
}

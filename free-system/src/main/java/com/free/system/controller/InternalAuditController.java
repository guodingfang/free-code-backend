package com.free.system.controller;

import com.free.common.core.R;
import com.free.system.mapper.SysLogMapper;
import com.free.system.model.dto.InternalAuditDTO;
import com.free.system.model.entity.SysLog;
import com.free.system.security.SensitiveTextMasker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 内部审计写入，供 free-page / free-knowledge 等业务服务调用。
 * 只接受内部 token，不经过网关。
 */
@Tag(name = "内部-审计", description = "业务服务写入 sys_log")
@RestController
@RequestMapping("/internal/audit")
@RequiredArgsConstructor
public class InternalAuditController {

    private final SysLogMapper logMapper;

    @Operation(summary = "写入审计日志")
    @PostMapping("/log")
    public R<Void> log(@Valid @RequestBody InternalAuditDTO dto) {
        SysLog log = new SysLog();
        log.setAction(dto.getAction());
        log.setActionLabel(dto.getActionLabel());
        log.setTargetType(dto.getTargetType());
        log.setTargetId(limit(dto.getTargetId(), 64));
        log.setDetail(SensitiveTextMasker.mask(limit(dto.getDetail(), 500)));
        log.setOperatorId(dto.getOperatorId());
        log.setOperator(dto.getOperator());
        log.setIp(limit(dto.getIp(), 64));
        log.setCreatedAt(LocalDateTime.now());
        logMapper.insert(log);
        return R.ok();
    }

    private String limit(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}

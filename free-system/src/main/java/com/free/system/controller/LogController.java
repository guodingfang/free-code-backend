package com.free.system.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.system.model.dto.LogListDTO;
import com.free.system.model.vo.LogVO;
import com.free.system.service.LogService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "操作日志", description = "审计日志查询")
@RestController
@RequestMapping("/api/logs")
@RequiredArgsConstructor
public class LogController {

    private final LogService logService;

    @Operation(summary = "日志列表", description = "分页查询操作日志，支持按关键词和操作类型筛选")
    @PostMapping("/list")
    public R<PageResult<LogVO>> list(@RequestBody LogListDTO dto) {
        return R.ok(logService.list(dto.getPage(), dto.getPageSize(), dto.getKeyword(), dto.getAction()));
    }
}

package com.free.knowledge.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.knowledge.model.dto.JobListDTO;
import com.free.knowledge.model.vo.JobVO;
import com.free.knowledge.service.JobService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "知识任务", description = "导入 / 重建 / 页面索引等任务的执行记录，用于排查与观测")
@RestController
@RequestMapping("/api/knowledge/jobs")
@RequiredArgsConstructor
public class JobController {

    private final JobService jobService;

    @Operation(summary = "任务列表",
            description = "按类型 / 状态 / 业务对象 / 模块 / 页面 / 操作人过滤，按创建时间倒序；分页参数在请求体")
    @PostMapping("/list")
    public R<PageResult<JobVO>> list(@RequestBody JobListDTO dto) {
        return R.ok(jobService.list(dto));
    }

    @Operation(summary = "任务详情", description = "id 走 query；不存在返回 1100")
    @GetMapping("/detail")
    public R<JobVO> detail(@RequestParam Long id) {
        return R.ok(jobService.detail(id));
    }
}

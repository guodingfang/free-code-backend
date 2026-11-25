package com.free.knowledge.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import com.free.knowledge.model.dto.TaskEnqueueDTO;
import com.free.knowledge.model.dto.TaskListDTO;
import com.free.knowledge.model.vo.TaskVO;
import com.free.knowledge.model.vo.TaskStatsVO;
import com.free.knowledge.service.TaskService;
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

/**
 * 知识域任务队列。
 * <p>
 * 队列是运维设施：读接口（list / detail / stats）要 {@code knowledge:task:view}，
 * 写接口（enqueue / retry / cancel / cleanup）要 {@code knowledge:task:manage}。
 * cleanup 会物理删除历史行，未授权用户不得触达。
 */
@Tag(name = "知识任务队列", description = "P2-3 后台任务：排队、重试、取消")
@RestController
@RequestMapping("/api/knowledge/tasks")
@RequiredArgsConstructor
public class TaskController {

    private final TaskService taskService;

    @Operation(summary = "提交任务")
    @RequirePerm("knowledge:task:manage")
    @PostMapping("/enqueue")
    public R<TaskVO> enqueue(@Valid @RequestBody TaskEnqueueDTO dto) {
        return R.ok(taskService.enqueue(dto, UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "任务列表")
    @RequirePerm("knowledge:task:view")
    @PostMapping("/list")
    public R<PageResult<TaskVO>> list(@RequestBody TaskListDTO dto) {
        return R.ok(taskService.list(dto));
    }

    @Operation(summary = "任务详情")
    @RequirePerm("knowledge:task:view")
    @GetMapping("/detail")
    public R<TaskVO> detail(@RequestParam Long id) {
        return R.ok(taskService.detail(id));
    }

    @Operation(summary = "任务统计")
    @RequirePerm("knowledge:task:view")
    @GetMapping("/stats")
    public R<TaskStatsVO> stats() {
        return R.ok(taskService.stats());
    }

    @Operation(summary = "清理已完成/已取消任务",
            description = "days 为保留天数，最小 1、最大 365；物理删除，不可恢复")
    @RequirePerm("knowledge:task:manage")
    @PostMapping("/cleanup")
    public R<Integer> cleanup(@RequestParam(defaultValue = "7") int days) {
        return R.ok(taskService.cleanupFinished(days));
    }

    @Operation(summary = "重试任务", description = "仅失败/已取消任务可重试")
    @RequirePerm("knowledge:task:manage")
    @PostMapping("/retry")
    public R<TaskVO> retry(@RequestBody IdDTO dto) {
        return R.ok(taskService.retry(dto.getId(), UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "取消任务", description = "仅排队中的任务可取消")
    @RequirePerm("knowledge:task:manage")
    @PostMapping("/cancel")
    public R<TaskVO> cancel(@RequestBody IdDTO dto) {
        return R.ok(taskService.cancel(dto.getId()));
    }
}

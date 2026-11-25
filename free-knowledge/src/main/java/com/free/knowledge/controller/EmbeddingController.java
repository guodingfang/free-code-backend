package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import com.free.knowledge.model.dto.EmbeddingRebuildDTO;
import com.free.knowledge.model.vo.EmbeddingProbeVO;
import com.free.knowledge.model.vo.EmbeddingRebuildResultVO;
import com.free.knowledge.model.vo.EmbeddingStatusVO;
import com.free.knowledge.service.EmbeddingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "知识向量", description = "embedding 配置状态、上游可用性探测与批量重建")
@RestController
@RequestMapping("/api/knowledge/embedding")
@RequiredArgsConstructor
public class EmbeddingController {

    private final EmbeddingService embeddingService;

    @Operation(summary = "embedding 状态",
            description = "返回开关、是否已配置、模型/维度，以及切块 embedding_status 计数；"
                    + "不访问上游，不返回 base-url 与密钥")
    @GetMapping("/status")
    public R<EmbeddingStatusVO> status() {
        return R.ok(embeddingService.status());
    }

    @Operation(summary = "embedding 可用性探测",
            description = "用固定短文本真实调用一次 embedding，返回可用性、实际维度与耗时；"
                    + "失败只返回脱敏原因。会消耗一次上游调用，按需使用")
    @PostMapping("/probe")
    public R<EmbeddingProbeVO> probe() {
        return R.ok(embeddingService.probe());
    }

    @Operation(summary = "批量向量化重建",
            description = "同步扫描当前版本切块，调用 embedding 并写入 Qdrant，落 jobType=embed 任务记录；"
                    + "单次上限由 knowledge.embedding.max-chunks-per-run 控制，超出返回 1001。"
                    + "force=false 时只处理未嵌入、失败或模型/维度与配置不一致的切块")
    @RequirePerm("knowledge:ops:manage")
    @PostMapping("/rebuild")
    public R<EmbeddingRebuildResultVO> rebuild(@RequestBody(required = false) EmbeddingRebuildDTO dto) {
        return R.ok(embeddingService.rebuild(dto, UserContext.getUserId(), UserContext.getUsername()));
    }
}

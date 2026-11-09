package com.free.knowledge.service;

import com.free.knowledge.model.dto.EmbeddingRebuildDTO;
import com.free.knowledge.model.vo.EmbeddingProbeVO;
import com.free.knowledge.model.vo.EmbeddingRebuildResultVO;
import com.free.knowledge.model.vo.EmbeddingStatusVO;

/**
 * embedding 配置状态、可用性探测与批量重建。
 */
public interface EmbeddingService {

    /** 配置 + 切块向量化计数，不访问上游 */
    EmbeddingStatusVO status();

    /** 用固定短文本真实调用一次 embedding，用于选择模型/排障 */
    EmbeddingProbeVO probe();

    /**
     * 同步批量向量化并写入 Qdrant，落 {@code rq_job(jobType=embed)}。
     * <p>
     * 单次最多处理 {@code knowledge.embedding.max-chunks-per-run} 个切块，超出报 1001；
     * 单批失败只标记该批 failed，不中断其余批次。
     */
    EmbeddingRebuildResultVO rebuild(EmbeddingRebuildDTO dto, Long userId, String username);

    /**
     * 定时增量向量化（阶段 2，方案 C）。
     * <p>
     * 只扫当前版本的待处理 / 失败 / 模型维度不一致的切块，单轮最多
     * {@code knowledge.embedding.auto.max-chunks-per-run} 个，剩余留到下一轮。
     * 未启用、未配置上游或没有待处理切块时返回 {@code null}，不落任务记录。
     * 不可用时只降级跳过，不影响 keyword 检索。
     */
    EmbeddingRebuildResultVO autoRun();
}

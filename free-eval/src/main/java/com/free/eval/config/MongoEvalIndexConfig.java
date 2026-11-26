package com.free.eval.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * 评测库的索引：**显式建立，不依赖注解自动创建**。
 * <p>
 * 为什么不用 {@code auto-index-creation: true}：
 * 它在生产是反模式 —— 每次启动都扫全集合比对索引定义，集合大了会拖慢启动；
 * 而且它建失败只会打一行日志，服务照常起来，于是「以为有唯一约束，其实没有」。
 * <p>
 * ⚠️ 这里有一处必须自己兜住的坑：实体上的 {@code @Indexed(unique = true)} 在
 * {@code auto-index-creation: false} 时**完全不生效**。早期配置注释写着
 * 「索引由 MongoEvalIndexConfig 显式建立」，但这个类当时并不存在 ——
 * 结果是全库只有 {@code _id_} 索引，{@code runId} / {@code version} / {@code taskId}
 * 的唯一约束从来没生效过。实测后果：题库一度出现「同一版本号两条记录」，
 * 因为唯一索引没兜住，并发下"先查后写"挡不住。
 * <p>
 * 因此这里的索引清单必须与实体上的 {@code @Indexed} 保持一致；
 * 加新的 {@code @Indexed} 时**同时**在这里补一行，否则又是一个静默失效。
 * <p>
 * 幂等：{@code ensureIndex} 对已存在的同定义索引是空操作，重复启动安全。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class MongoEvalIndexConfig implements ApplicationRunner {

    private final MongoTemplate mongoTemplate;

    /** 是否在启动时建索引。默认开；多实例并发启动时若嫌吵可关掉，改由运维单独执行。 */
    private final boolean enabled;

    public MongoEvalIndexConfig(
            MongoTemplate mongoTemplate,
            @Value("${eval.mongo.ensure-index:true}") boolean enabled) {
        this.mongoTemplate = mongoTemplate;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("eval.mongo.ensure-index=false，跳过索引建立（需运维另行确保唯一约束存在）");
            return;
        }
        try {
            ensure("ai_eval_case_sets",
                    new Index().on("version", Sort.Direction.ASC).unique().named("uk_case_set_version"),
                    new Index().on("active", Sort.Direction.ASC).named("idx_case_set_active"));

            ensure("ai_eval_capability_rules",
                    new Index().on("version", Sort.Direction.ASC).unique().named("uk_cap_rule_version"),
                    new Index().on("active", Sort.Direction.ASC).named("idx_cap_rule_active"));

            ensure("ai_eval_policy",
                    new Index().on("version", Sort.Direction.ASC).named("idx_policy_version"),
                    new Index().on("active", Sort.Direction.ASC).named("idx_policy_active"));

            ensure("ai_eval_run_tasks",
                    new Index().on("taskId", Sort.Direction.ASC).unique().named("uk_task_id"),
                    new Index().on("status", Sort.Direction.ASC).named("idx_task_status"),
                    // 执行器每 20 秒按「状态 + 创建时间」捞待办任务；没有这个索引会全表扫
                    new Index().on("status", Sort.Direction.ASC)
                            .on("createdAt", Sort.Direction.ASC).named("idx_task_status_created"));

            ensure("ai_eval_runs",
                    new Index().on("runId", Sort.Direction.ASC).unique().named("uk_run_id"),
                    // 回归看板取最近 200 条，按 generatedAt 倒序
                    new Index().on("generatedAt", Sort.Direction.DESC).named("idx_run_generated"));

            ensure("ai_eval_baselines",
                    new Index().on("runId", Sort.Direction.ASC).unique().named("uk_baseline_run_id"));

            log.info("free_eval 索引已就绪（唯一约束：case_set.version / cap_rule.version / "
                    + "task.taskId / run.runId / baseline.runId）");
        } catch (RuntimeException e) {
            // 建索引失败不该让服务起不来：评测仍可跑，但要让人知道唯一约束可能缺失。
            // 唯一索引建失败最常见的原因是**已有重复数据**，所以把排查方向写进日志。
            log.error("建立 free_eval 索引失败：唯一约束可能未生效。"
                    + "若提示 duplicate key，先用 aggregate 查出重复的 runId/version/taskId 并清理：{}",
                    e.getMessage());
        }
    }

    private void ensure(String collection, Index... indexes) {
        IndexOperations ops = mongoTemplate.indexOps(collection);
        for (Index index : indexes) {
            ops.ensureIndex(index);
        }
        log.debug("索引已确保：{} ({} 个)", collection, indexes.length);
    }
}

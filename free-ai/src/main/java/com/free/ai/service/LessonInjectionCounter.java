package com.free.ai.service;

import com.free.ai.model.document.AiGenLesson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 规则注入次数计数器。
 * <p>
 * <b>为什么需要它</b>：效果回写原来每次都用「窗口内的样本数」覆盖 {@code injectionCount}，
 * 于是这个数永远在几十上下浮动，而"毕业"的门槛是「累计注入 500 次」——
 * 一个永远达不到的门槛等于没有门槛。而且累计值**无法从历史回填**，
 * 所以这件事必须在第一次注入时就做对。
 * <p>
 * <b>为什么不每次生成都写 Mongo</b>：注入是每次生成都发生的主链路，
 * 每条规则一次 {@code updateOne} 会把写压力放到最热路径上。
 * 这里在内存累加，每 60 秒批量 {@code $inc} 一次 ——
 * 代价是"页面上的注入次数最多滞后 1 分钟"，收益是主链路零额外写入。
 * <p>
 * 计数器是**进程内**的：多实例部署时各算各的，最终都会累加到库里（{@code $inc} 天然幂等）。
 * 进程重启会丢掉最多 60 秒的增量 —— 这个误差相对 500 次的门槛可以忽略。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LessonInjectionCounter {

    private final MongoTemplate mongoTemplate;

    /** 规则 id → 自上次落库以来的注入次数 */
    private final ConcurrentHashMap<String, AtomicLong> pending = new ConcurrentHashMap<>();

    /**
     * 记一次注入。
     * <p>
     * 只记**真正进了 prompt** 的规则：预算裁掉的那条不该算，
     * 否则它的效果回写会把"没注入过"当成"注入了但没用"。
     */
    public void record(List<String> lessonIds) {
        if (lessonIds == null || lessonIds.isEmpty()) {
            return;
        }
        for (String id : lessonIds) {
            if (id != null && !id.isBlank()) {
                pending.computeIfAbsent(id, key -> new AtomicLong()).incrementAndGet();
            }
        }
    }

    /** 当前内存里还没落库的增量（测试与排查用） */
    public long pendingCount(String lessonId) {
        AtomicLong counter = pending.get(lessonId);
        return counter == null ? 0L : counter.get();
    }

    /**
     * 批量落库：{@code $inc} 而不是覆盖，所以多实例并发安全，也不会把别人的增量冲掉。
     * <p>
     * 间隔 60 秒：比"每次生成写一次"轻三个数量级，又比"每天一次"能让人在页面上看到变化。
     */
    @Scheduled(fixedDelayString = "${ai.lessons.inject-flush-ms:60000}",
            initialDelayString = "${ai.lessons.inject-flush-initial-delay-ms:30000}")
    public void flush() {
        if (pending.isEmpty()) {
            return;
        }
        int flushed = 0;
        for (Map.Entry<String, AtomicLong> entry : pending.entrySet()) {
            long delta = entry.getValue().getAndSet(0);
            if (delta <= 0) {
                continue;
            }
            try {
                mongoTemplate.updateFirst(
                        Query.query(Criteria.where("_id").is(entry.getKey())),
                        new Update()
                                .inc("injectionCount", delta)
                                .set("lastInjectedAt", LocalDateTime.now()),
                        AiGenLesson.class);
                flushed++;
            } catch (RuntimeException e) {
                // 落库失败把增量还回去，下一轮再试 —— 丢了就等于这次注入从没发生
                entry.getValue().addAndGet(delta);
                log.warn("规则注入次数落库失败 id={}: {}", entry.getKey(), e.getMessage());
            }
        }
        if (flushed > 0) {
            log.debug("规则注入次数已落库 {} 条", flushed);
        }
    }
}

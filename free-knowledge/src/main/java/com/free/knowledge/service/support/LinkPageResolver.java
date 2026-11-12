package com.free.knowledge.service.support;

import com.free.knowledge.client.page.MetaResolution;
import com.free.knowledge.client.page.PageMetaClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 关联查询里的页面名称解析与失效判定。
 * <p>
 * 页面服务不可达时返回 {@code unreachable}，页面确认不存在时返回 {@code missing}。
 */
@Component
@RequiredArgsConstructor
public class LinkPageResolver {

    private final PageMetaClient pageMetaClient;

    public PageName resolve(Long pageId, Map<Long, PageName> cache) {
        return cache.computeIfAbsent(pageId, key -> {
            MetaResolution<PageMetaClient.FetchedPage> resolved =
                    pageMetaClient.resolvePublished(key, "dev");
            if (resolved.ok()) {
                return new PageName(resolved.value().pageName(), null);
            }
            return new PageName(null, staleReasonOf(resolved));
        });
    }

    /**
     * 只有对方服务不可达时才标 unreachable；业务错误（1100 / 空 page）都视为目标已不存在。
     */
    public String staleReasonOf(MetaResolution<?> resolution) {
        if (resolution.ok()) {
            return null;
        }
        return resolution.status() == MetaResolution.Status.UNAVAILABLE
                ? "unreachable" : "missing";
    }

    public record PageName(String name, String staleReason) {
        public boolean stale() {
            return staleReason != null;
        }
    }
}

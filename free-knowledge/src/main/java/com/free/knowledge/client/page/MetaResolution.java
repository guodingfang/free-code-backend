package com.free.knowledge.client.page;

/**
 * 跨服务只读解析结果。
 * <p>
 * 知识域回填名称、判断关联是否失效时，需要区分「目标确实不存在」与「对方服务暂时不可达」：
 * 前者可以提示用户解除关联，后者只应展示「可能失效」，不能据此删数据。
 */
public record MetaResolution<T>(T value, Status status) {

    public enum Status {
        /** 解析成功 */
        OK,
        /** 目标不存在 / 未部署（业务错误、空数据） */
        NOT_FOUND,
        /** 对方服务不可达或响应不可解析，目标是否存在未知 */
        UNAVAILABLE
    }

    public boolean ok() {
        return status == Status.OK;
    }

    public static <T> MetaResolution<T> ok(T value) {
        return new MetaResolution<>(value, Status.OK);
    }

    public static <T> MetaResolution<T> notFound() {
        return new MetaResolution<>(null, Status.NOT_FOUND);
    }

    public static <T> MetaResolution<T> unavailable() {
        return new MetaResolution<>(null, Status.UNAVAILABLE);
    }
}

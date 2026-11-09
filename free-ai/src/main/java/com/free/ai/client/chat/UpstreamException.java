package com.free.ai.client.chat;

/**
 * 上游非 2xx 响应。body 只用于内部映射与排障，不原样返回给前端。
 */
public class UpstreamException extends RuntimeException {

    private final int status;
    private final String body;

    public UpstreamException(int status, String body) {
        super("上游 AI 服务返回 HTTP " + status);
        this.status = status;
        this.body = body;
    }

    public int getStatus() {
        return status;
    }

    public String getBody() {
        return body;
    }
}

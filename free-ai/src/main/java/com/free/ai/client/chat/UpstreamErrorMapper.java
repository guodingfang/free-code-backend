package com.free.ai.client.chat;

import io.netty.handler.timeout.ReadTimeoutException;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.Exceptions;

import java.util.concurrent.TimeoutException;

/**
 * 把上游异常映射成对用户友好、且不泄露上游细节的业务错误。
 */
@Component
public class UpstreamErrorMapper {

    public MappedError map(Throwable throwable) {
        Throwable error = Exceptions.unwrap(throwable);

        if (error instanceof UpstreamException upstream) {
            int status = upstream.getStatus();
            if (status == 401 || status == 403) {
                return new MappedError(1200, "AI 服务鉴权失败，请联系管理员", false);
            }
            if (status == 402) {
                return new MappedError(1200, "AI 服务额度不足，请联系管理员", false);
            }
            if (status == 429) {
                return new MappedError(1200, "AI 服务繁忙，请稍后重试", true);
            }
            if (status >= 500) {
                return new MappedError(1200, "AI 服务暂不可用，请稍后重试", true);
            }
            if (status == 400) {
                return new MappedError(1200, "AI 服务无法处理本次请求，请调整内容后重试", false);
            }
            return new MappedError(1200, "AI 服务调用失败，请稍后重试", false);
        }

        if (error instanceof TimeoutException || error instanceof ReadTimeoutException) {
            return new MappedError(1200, "AI 服务响应超时，请稍后重试", true);
        }
        if (error instanceof WebClientRequestException) {
            return new MappedError(1200, "AI 服务连接失败，请稍后重试", true);
        }
        return new MappedError(5000, "AI 服务异常", false);
    }
}

package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 极简 CDP（Chrome DevTools Protocol）客户端。
 * <p>
 * 为什么不用 Playwright/Selenium：本仓库的 Maven 是**离线**构建（{@code mvn -o}），
 * 引新依赖要联网；而 CDP 本身就只是「WebSocket 上发 JSON」，JDK 自带的
 * {@link java.net.http.WebSocket} 足够。原 Node 脚本同样没有用 puppeteer，
 * 就是这么手写的 —— 这里只是换了个语言。
 * <p>
 * ⚠️ 最容易写错的一处：{@code onText(CharSequence, boolean last)} 是**分片**投递的。
 * {@code Page.captureScreenshot} 返回的 base64 动辄上百 KB，必然分成多个片段到达，
 * 必须累积到 {@code last=true} 才能解析。早期若直接用最后一次片段去 {@code readTree}，
 * 会得到"偶发 JSON 解析失败"，且只在截图较大时出现 —— 最难查的那类 bug。
 */
public final class CdpClient implements WebSocket.Listener {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final WebSocket socket;
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final List<JsonNode> events = new ArrayList<>();
    private final StringBuilder fragment = new StringBuilder();
    private long nextId = 1;

    private CdpClient(WebSocket socket) {
        this.socket = socket;
    }

    /**
     * 连接到 {@code wsUrl}（来自 {@code http://host:port/json/list} 的
     * {@code webSocketDebuggerUrl}）。
     */
    public static CdpClient connect(String wsUrl, Duration timeout) throws Exception {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        CdpClient[] holder = new CdpClient[1];
        CompletableFuture<WebSocket> future = httpClient.newWebSocketBuilder()
                .connectTimeout(timeout)
                .buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
                    @Override
                    public void onOpen(WebSocket webSocket) {
                        holder[0] = new CdpClient(webSocket);
                        webSocket.request(1);
                    }

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        if (holder[0] != null) {
                            holder[0].accumulate(data, last);
                        }
                        webSocket.request(1);
                        return null;
                    }

                    @Override
                    public void onError(WebSocket webSocket, Throwable error) {
                        if (holder[0] != null) {
                            holder[0].failAll(error);
                        }
                    }
                });
        WebSocket socket = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (holder[0] == null) {
            throw new IllegalStateException("CDP 连接未就绪");
        }
        holder[0].setSocket(socket);
        return holder[0];
    }

    private WebSocket ws;

    private void setSocket(WebSocket socket) {
        this.ws = socket;
    }

    /** 分片累积：只有 last=true 时才是完整的一条消息 */
    private void accumulate(CharSequence data, boolean last) {
        fragment.append(data);
        if (!last) {
            return;
        }
        String text = fragment.toString();
        fragment.setLength(0);
        JsonNode node;
        try {
            node = MAPPER.readTree(text);
        } catch (Exception e) {
            return;
        }
        if (node.hasNonNull("id")) {
            CompletableFuture<JsonNode> future = pending.remove(node.path("id").asLong());
            if (future != null) {
                future.complete(node);
            }
        } else if (node.hasNonNull("method")) {
            synchronized (events) {
                events.add(node);
            }
        }
    }

    private void failAll(Throwable error) {
        pending.forEach((id, future) -> future.completeExceptionally(error));
        pending.clear();
    }

    /** 发一条 CDP 命令并等结果 */
    public JsonNode call(String method, Map<String, Object> params, Duration timeout) {
        long id = nextId++;
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("id", id);
        payload.put("method", method);
        if (params != null && !params.isEmpty()) {
            payload.set("params", MAPPER.valueToTree(params));
        }
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            ws.sendText(payload.toString(), true).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            pending.remove(id);
            throw new IllegalStateException("CDP 调用失败 " + method + ": " + e.getMessage(), e);
        }
    }

    /** 取走已收集的事件（并清空，避免下一轮重复统计） */
    public List<JsonNode> drainEvents() {
        synchronized (events) {
            List<JsonNode> copy = new ArrayList<>(events);
            events.clear();
            return copy;
        }
    }

    public void close() {
        try {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done")
                    .get(3, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // 关闭失败不影响结论；Chrome 进程会被 EvalRenderService 强杀
        }
    }
}

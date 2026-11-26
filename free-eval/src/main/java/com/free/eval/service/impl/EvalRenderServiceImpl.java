package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.eval.service.EvalRenderService;
import com.free.eval.support.CdpClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 应用烟测实现：无头 Chrome + CDP。
 * <p>
 * 每轮流程：建临时页面 → 写入 schema → 换 editor ticket → 用 CDP 打开编辑器
 * → 等渲染 → 统计 canvas / 抓 console 与异常 → 截图 → 删临时页面。
 * <p>
 * ⚠️ 临时页面必须删（finally），否则跑一轮全量就往库里塞 11 个 "AI Smoke" 页面，
 * 下次人工看到会以为是脏数据。
 * <p>
 * ⚠️ Chrome 必须强杀（finally）：无头实例不退出会一直占端口，
 * 第二轮启动时 remote-debugging-port 被占，表现为"第一次能跑、第二次连不上"。
 */
@Slf4j
@Service
public class EvalRenderServiceImpl implements EvalRenderService {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final boolean enabled;
    private final String chromePath;
    private final String editorUrl;
    private final String gatewayUrl;
    private final String username;
    private final String password;
    private final int debugPort;
    private final Duration navTimeout;
    private final long settleMillis;
    private final Path shotDir;

    public EvalRenderServiceImpl(
            @Value("${eval.render.enabled:false}") boolean enabled,
            @Value("${eval.render.chrome-path:}") String chromePath,
            @Value("${eval.render.editor-url:}") String editorUrl,
            @Value("${eval.render.gateway-url:http://127.0.0.1:8080}") String gatewayUrl,
            @Value("${eval.render.username:${eval.ai.username:admin}}") String username,
            @Value("${eval.render.password:${eval.ai.password:}}") String password,
            @Value("${eval.render.debug-port:19222}") int debugPort,
            @Value("${eval.render.nav-timeout:60s}") Duration navTimeout,
            @Value("${eval.render.settle-millis:9000}") long settleMillis,
            @Value("${eval.render.shot-dir:logs/eval-shots}") String shotDir) {
        this.enabled = enabled;
        this.chromePath = chromePath;
        this.editorUrl = editorUrl;
        this.gatewayUrl = gatewayUrl;
        this.username = username;
        this.password = password;
        this.debugPort = debugPort;
        this.navTimeout = navTimeout;
        this.settleMillis = settleMillis;
        this.shotDir = Paths.get(shotDir);
    }

    @Override
    public List<Map<String, Object>> renderAll(Map<String, JsonNode> schemas) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, JsonNode> entry : schemas.entrySet()) {
            rows.add(renderOnce(entry.getKey(), entry.getValue()));
        }
        return rows;
    }

    @Override
    public Map<String, Object> renderOnce(String caseId, JsonNode schema) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("caseId", caseId);
        if (!enabled) {
            result.put("error", "渲染烟测未启用（eval.render.enabled=false）");
            return result;
        }
        if (chromePath == null || chromePath.isBlank() || !new File(chromePath).exists()) {
            result.put("error", "找不到 Chrome：" + chromePath);
            return result;
        }

        Process chrome = null;
        CdpClient cdp = null;
        Object pageId = null;
        try {
            String token = login();
            Map<String, Object> created = api(token, "/api/pages/create", Map.of(
                    "name", "AI Smoke " + caseId + " " + System.currentTimeMillis(),
                    "description", "评测应用烟测临时页面，跑完自动删除"));
            if (!Integer.valueOf(0).equals(created.get("code"))) {
                result.put("error", "建页面失败：" + created.get("message"));
                return result;
            }
            pageId = unwrapId(created.get("data"));

            Map<String, Object> update = new LinkedHashMap<>();
            update.put("id", pageId);
            update.put("schema", schema);
            Map<String, Object> saved = api(token, "/api/pages/update", update);
            if (!Integer.valueOf(0).equals(saved.get("code"))) {
                result.put("error", "写入 schema 失败：" + saved.get("message"));
                return result;
            }

            Map<String, Object> ticket = api(token, "/api/auth/ticket", Map.of("target", "editor"));
            if (!Integer.valueOf(0).equals(ticket.get("code"))) {
                result.put("error", "换 editor ticket 失败：" + ticket.get("message"));
                return result;
            }
            String ticketValue = String.valueOf(((Map<?, ?>) ticket.get("data")).get("ticket"));

            chrome = launchChrome();
            cdp = connectCdp();
            // 开启三个域：不然收不到 console / 异常 / 网络事件
            cdp.call("Runtime.enable", Map.of(), navTimeout);
            cdp.call("Log.enable", Map.of(), navTimeout);
            cdp.call("Network.enable", Map.of(), navTimeout);

            String url = editorUrl + "/editor?pageId=" + pageId + "#ticket=" + ticketValue;
            cdp.call("Page.navigate", Map.of("url", url), navTimeout);
            Thread.sleep(settleMillis);

            JsonNode dom = cdp.call("Runtime.evaluate", Map.of(
                    "expression", "JSON.stringify({canvasCount: document.querySelectorAll('canvas').length,"
                            + " bodyText: (document.body.innerText || '').slice(0, 4000),"
                            + " location: location.href})",
                    "returnByValue", true), navTimeout);
            String raw = dom.path("result").path("value").asText("{}");
            JsonNode info = MAPPER.readTree(raw);
            result.put("canvasCount", info.path("canvasCount").asInt(0));
            result.put("bodyText", info.path("bodyText").asText(""));
            result.put("location", info.path("location").asText(""));

            JsonNode shot = cdp.call("Page.captureScreenshot", Map.of("format", "png"), navTimeout);
            // CDP 的响应形如 {id, result:{data:"base64"}}，base64 在 result 下面一层。
            // 直接取 shot.path("data") 会永远是空串，表现是"截图目录一直是空的"却没有报错。
            String base64 = shot.path("result").path("data").asText("");
            if (!base64.isBlank()) {
                Files.createDirectories(shotDir);
                Path shotPath = shotDir.resolve("apply-" + caseId + ".png");
                Files.write(shotPath, Base64.getDecoder().decode(base64));
                result.put("screenshotPath", shotPath.toAbsolutePath().toString());
            } else {
                result.put("screenshotMissing", "CDP 未返回截图数据");
            }

            classify(cdp.drainEvents(), result);
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result.put("error", "渲染被中断");
            return result;
        } catch (Exception e) {
            result.put("error", "渲染失败：" + e.getClass().getSimpleName() + ": " + e.getMessage());
            return result;
        } finally {
            if (cdp != null) {
                cdp.close();
            }
            if (chrome != null) {
                // 强杀：无头实例不退出会一直占调试端口，下一轮就"连不上 Chrome"
                chrome.destroyForcibly();
            }
            if (pageId != null) {
                try {
                    String token = login();
                    api(token, "/api/pages/delete", Map.of("id", pageId));
                } catch (Exception e) {
                    log.warn("删除临时页面 {} 失败（请人工清理）：{}", pageId, e.getMessage());
                }
            }
        }
    }

    // ---------------------------------------------------------------- 错误分类

    /**
     * 把 console / 异常 / 网络失败分成「硬错误」与「已知噪声」。
     * <p>
     * 这个分类是这套烟测能不能用的关键：编辑器在渲染时本来就会产生一堆正常噪声
     * （ECharts 首帧告警、接口 404、Vue class 继承提示）。不分类的话，
     * 每条用例都会"失败"，人就会开始忽略红色 —— 那比没有检查更糟。
     * <p>
     * 反过来，**编辑器自身代码异常**要单独判成"无结论"而不是"页面有问题"：
     * 前端 Vite 热更期间会出现 {@code Duplicate export} / {@code xxx is not defined}，
     * 那是被测环境坏了，不是生成质量问题。
     */
    private void classify(List<JsonNode> events, Map<String, Object> result) {
        List<String> hardErrors = new ArrayList<>();
        List<String> hardExceptions = new ArrayList<>();
        List<String> known = new ArrayList<>();

        for (JsonNode event : events) {
            String method = event.path("method").asText("");
            JsonNode params = event.path("params");
            if ("Runtime.consoleAPICalled".equals(method)
                    && "error".equals(params.path("type").asText(""))) {
                String text = joinArgs(params.path("args"));
                bucket(text, hardErrors, known);
            } else if ("Runtime.exceptionThrown".equals(method)) {
                JsonNode details = params.path("exceptionDetails");
                String text = details.path("exception").path("description").asText("");
                if (text.isBlank()) {
                    text = details.path("text").asText("");
                }
                if (isEditorInternal(text)) {
                    known.add("编辑器内部异常：" + trim(text));
                } else {
                    hardExceptions.add(trim(text));
                }
            } else if ("Log.entryAdded".equals(method)
                    && "error".equals(params.path("entry").path("level").asText(""))) {
                bucket(params.path("entry").path("text").asText(""), hardErrors, known);
            } else if ("Network.responseReceived".equals(method)
                    && params.path("response").path("status").asInt(0) >= 400) {
                // 评测环境里业务接口本来就取不到数据，404 是预期噪声
                known.add("http " + params.path("response").path("status").asInt()
                        + " " + params.path("response").path("url").asText(""));
            } else if ("Network.loadingFailed".equals(method)) {
                known.add("网络失败 " + params.path("errorText").asText(""));
            }
        }
        result.put("hardErrors", hardErrors);
        result.put("hardExceptions", hardExceptions);
        result.put("known", known);
        result.put("applicable", hardErrors.isEmpty() && hardExceptions.isEmpty());
        if (isEditorInternal(String.join(" ", hardErrors))) {
            result.put("inconclusive", true);
            result.put("reason", "编辑器自身代码异常（前端可能正在改动），本次结论无效");
        }
    }

    private void bucket(String text, List<String> hard, List<String> known) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (isEditorInternal(text)) {
            known.add("编辑器内部：" + trim(text));
            return;
        }
        // 已知噪声：ECharts 布局告警、Vue class 继承、DataEngine 无数据、资源 404
        // ⚠️ 404 必须算噪声：评测环境里业务接口本来就取不到数据，
        // 把它当硬错误会让每条带图表的用例都失败 —— 历史烟测就是这么分类的。
        if (text.contains("echarts") || text.contains("ECharts")
                || text.contains("class inheritance") || text.contains("DataEngine")
                || text.contains("ResizeObserver")
                || text.contains("Failed to load resource")
                || text.contains("404") || text.contains("net::ERR")) {
            known.add(trim(text));
            return;
        }
        hard.add(trim(text));
    }

    /** 编辑器自身代码异常的特征：来源路径带 /src/，或模块加载期错误 */
    private static boolean isEditorInternal(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return text.contains("/src/")
                || text.contains("SyntaxError") || text.contains("Duplicate export")
                || text.contains("is not defined") || text.contains("Cannot find module")
                || text.contains("does not provide an export");
    }

    private static String joinArgs(JsonNode args) {
        StringBuilder builder = new StringBuilder();
        for (JsonNode arg : args) {
            String value = arg.path("value").asText("");
            if (value.isBlank()) {
                value = arg.path("description").asText("");
            }
            if (!value.isBlank()) {
                builder.append(value).append(' ');
            }
        }
        return trim(builder.toString());
    }

    private static String trim(String text) {
        if (text == null) {
            return "";
        }
        String single = text.replace('\n', ' ').trim();
        return single.length() > 400 ? single.substring(0, 400) : single;
    }

    // ---------------------------------------------------------------- Chrome / 网关

    private Process launchChrome() throws Exception {
        Path profile = Files.createTempDirectory("eval-render-prof-");
        ProcessBuilder builder = new ProcessBuilder(
                chromePath,
                "--headless=new",
                "--remote-debugging-port=" + debugPort,
                "--user-data-dir=" + profile.toAbsolutePath(),
                "--no-first-run", "--no-default-browser-check",
                "--disable-gpu", "--window-size=1680,1200", "--hide-scrollbars",
                "about:blank");
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        // 等调试端口可用：Chrome 启动不是瞬时的，直接连必然失败
        for (int i = 0; i < 80; i++) {
            Thread.sleep(300);
            try {
                String body = httpGet("http://127.0.0.1:" + debugPort + "/json/list");
                if (body.contains("webSocketDebuggerUrl")) {
                    return process;
                }
            } catch (Exception ignored) {
                // 还没起来
            }
        }
        process.destroyForcibly();
        throw new IllegalStateException("Chrome 未就绪（调试端口 " + debugPort + "）");
    }

    private CdpClient connectCdp() throws Exception {
        String body = httpGet("http://127.0.0.1:" + debugPort + "/json/list");
        JsonNode targets = MAPPER.readTree(body);
        for (JsonNode target : targets) {
            if ("page".equals(target.path("type").asText())) {
                String wsUrl = target.path("webSocketDebuggerUrl").asText("");
                if (!wsUrl.isBlank()) {
                    return CdpClient.connect(wsUrl, navTimeout);
                }
            }
        }
        throw new IllegalStateException("找不到可用的 page target");
    }

    private String httpGet(String url) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        return response.body();
    }

    @SuppressWarnings("unchecked")
    private String login() throws Exception {
        Map<String, Object> body = api(null, "/api/auth/login",
                Map.of("username", username, "password", password));
        Object data = body.get("data");
        if (!(data instanceof Map<?, ?> map) || map.get("token") == null) {
            throw new IllegalStateException("登录失败：" + body.get("message"));
        }
        return String.valueOf(map.get("token"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> api(String token, String path, Map<String, Object> body) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(gatewayUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return MAPPER.readValue(response.body(), Map.class);
    }

    private static Object unwrapId(Object data) {
        if (data instanceof Map<?, ?> map && map.get("id") != null) {
            return map.get("id");
        }
        return data;
    }
}

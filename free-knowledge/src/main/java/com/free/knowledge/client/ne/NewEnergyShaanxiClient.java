package com.free.knowledge.client.ne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 陕西新能源首页取数客户端。
 * <p>
 * 该上游使用 JWT + 租户头，token 由环境变量/Nacos 注入，不写入仓库。
 */
@Slf4j
@Component
public class NewEnergyShaanxiClient {

    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;

    @Value("${knowledge.new-energy-shaanxi.base-url:http://1.71.160.244:892}")
    private String baseUrl;
    @Value("${knowledge.new-energy-shaanxi.token:}")
    private String token;
    @Value("${knowledge.new-energy-shaanxi.tenant-id:}")
    private String tenantId;
    @Value("${knowledge.new-energy-shaanxi.tenant-id-list:}")
    private String tenantIdList;
    @Value("${knowledge.new-energy-shaanxi.app-id:}")
    private String appId;
    @Value("${knowledge.new-energy-shaanxi.tenant-type:2}")
    private String tenantType;

    public NewEnergyShaanxiClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(10000);
        this.restTemplate = new RestTemplate(factory);
    }

    public boolean isConfigured() {
        return token != null && !token.isBlank();
    }

    public Long tokenExpireAtMillis() {
        if (!isConfigured()) {
            return null;
        }
        try {
            String[] parts = token.split("\\.");
            if (parts.length < 2) {
                return null;
            }
            String payload = new String(Base64.getUrlDecoder().decode(parts[1]));
            JsonNode node = objectMapper.readTree(payload);
            JsonNode expire = node.get("expire_time");
            return expire == null || expire.isNull() ? null : expire.asLong();
        } catch (Exception e) {
            return null;
        }
    }

    public boolean isTokenExpired() {
        Long expireAt = tokenExpireAtMillis();
        return expireAt != null && expireAt < System.currentTimeMillis();
    }

    public boolean probe() {
        try {
            fetchHome(LocalDate.now().minusDays(1).toString());
            return true;
        } catch (Exception e) {
            log.warn("newEnergyShaanxi 健康探测失败: {}", e.getMessage());
            return false;
        }
    }

    public HomeMetrics fetchHome(String nowSubDate) {
        JsonNode data = postData("/api/newEnergyShaanxi/neHomePage/neYearAndMonthRevenue", nowSubDate);
        return new HomeMetrics(
                text(data, "yearSum"), text(data, "monthSum"),
                text(data, "monthElectric"), text(data, "monthPrice"),
                text(data, "yearSub"), text(data, "monthSub"),
                text(data, "monthElectricSub"), text(data, "monthPriceSub"));
    }

    public java.util.List<RevenuePoint> fetchRevenueTrend(String nowSubDate) {
        JsonNode data = postData("/api/newEnergyShaanxi/neHomePage/reRevenueLastTenDays", nowSubDate);
        if (!data.isArray()) {
            throw new IllegalStateException("newEnergyShaanxi 营收趋势返回非数组");
        }
        java.util.List<RevenuePoint> points = new java.util.ArrayList<>();
        for (JsonNode node : data) {
            points.add(new RevenuePoint(text(node, "date"), text(node, "totalRevenue"),
                    text(node, "mediumLongRevenue"), text(node, "spotGoodsRevenue")));
        }
        return points;
    }

    private JsonNode postData(String path, String nowSubDate) {
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("newEnergyShaanxi token 未配置");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("token", token);
        headers.set("tenantType", tenantType);
        headers.set("tenantId", tenantId);
        headers.set("tenantIdList", tenantIdList);
        headers.set("appId", appId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", 2);
        body.put("nowSubDate", nowSubDate == null || nowSubDate.isBlank()
                ? LocalDate.now().minusDays(1).toString() : nowSubDate);
        String response;
        try {
            response = restTemplate.postForObject(
                    baseUrl + path, new HttpEntity<>(body, headers), String.class);
        } catch (Exception e) {
            throw new IllegalStateException("newEnergyShaanxi 请求失败: " + e.getMessage(), e);
        }
        try {
            JsonNode root = objectMapper.readTree(response == null ? "" : response);
            int status = root.path("status").asInt(-1);
            if (status != 200) {
                throw new IllegalStateException("newEnergyShaanxi 返回 status=" + status
                        + ", message=" + root.path("message").asText(""));
            }
            return root.path("data");
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("newEnergyShaanxi 响应解析失败", e);
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    public record HomeMetrics(String yearRevenue, String monthRevenue,
                              String monthElectric, String monthPrice,
                              String yearSub, String monthSub,
                              String monthElectricSub, String monthPriceSub) {
    }

    public record RevenuePoint(String date, String totalRevenue,
                               String mediumLongRevenue, String spotGoodsRevenue) {
    }
}

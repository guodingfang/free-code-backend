package com.free.knowledge.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.ne.NewEnergyShaanxiClient;
import com.free.knowledge.model.dto.MetricTrendDTO;
import com.free.knowledge.model.dto.MetricValuesDTO;
import com.free.knowledge.model.vo.MetricTrendVO;
import com.free.knowledge.model.vo.MetricValueHealthVO;
import com.free.knowledge.model.vo.MetricValueVO;
import com.free.knowledge.service.MetricValueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class MetricValueServiceImpl implements MetricValueService {

    private static final String SOURCE = "newEnergyShaanxi";
    private static final List<String> SUPPORTED = List.of(
            "NE_YEAR_REVENUE", "NE_MONTH_REVENUE", "NE_MONTH_ELECTRIC", "NE_MONTH_PRICE");
    private static final Duration FRESH_TTL = Duration.ofMinutes(5);
    private static final Duration STALE_TTL = Duration.ofHours(24);
    private static final String KEY_PREFIX = "knowledge:metric:values:v1:";

    private final NewEnergyShaanxiClient client;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    @Override
    public List<MetricValueVO> values(MetricValuesDTO dto) {
        List<String> codes = dto.getCodes() == null || dto.getCodes().isEmpty()
                ? new ArrayList<>(SUPPORTED) : dto.getCodes().stream().distinct().sorted().toList();
        if (codes.stream().noneMatch(SUPPORTED::contains)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "没有可识别的指标 code");
        }
        String nowSubDate = resolveDate(dto.getNowSubDate());
        String key = key(nowSubDate, codes);

        List<MetricValueVO> cached = read(key, false);
        if (cached != null) {
            return cached;
        }
        try {
            NewEnergyShaanxiClient.HomeMetrics metrics = client.fetchHome(nowSubDate);
            List<MetricValueVO> result = map(codes, metrics);
            write(key, result);
            return result;
        } catch (Exception e) {
            log.warn("newEnergyShaanxi 指标取数失败，尝试 stale: {}", e.getMessage());
            List<MetricValueVO> stale = read(staleKey(key), true);
            if (stale != null) {
                return stale;
            }
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "指标取数失败: " + e.getMessage());
        }
    }

    @Override
    public MetricTrendVO trend(MetricTrendDTO dto) {
        if (dto.getCode() != null && !dto.getCode().isBlank()
                && !"NE_REVENUE_TREND".equals(dto.getCode())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的趋势 code: " + dto.getCode());
        }
        String nowSubDate = resolveDate(dto.getNowSubDate());
        String key = trendKey(nowSubDate);
        MetricTrendVO cached = readTrend(key, false);
        if (cached != null) {
            return cached;
        }
        try {
            List<MetricTrendVO.Point> points = client.fetchRevenueTrend(nowSubDate).stream()
                    .map(p -> MetricTrendVO.Point.builder()
                            .date(p.date())
                            .totalRevenue(p.totalRevenue())
                            .mediumLongRevenue(p.mediumLongRevenue())
                            .spotGoodsRevenue(p.spotGoodsRevenue())
                            .build())
                    .toList();
            MetricTrendVO result = MetricTrendVO.builder()
                    .code("NE_REVENUE_TREND").name("最近10天营收").unit("元")
                    .points(points).stale(false).asOf(LocalDateTime.now())
                    .build();
            writeTrend(key, result);
            return result;
        } catch (Exception e) {
            log.warn("newEnergyShaanxi 营收趋势取数失败，尝试 stale: {}", e.getMessage());
            MetricTrendVO stale = readTrend(staleKey(key), true);
            if (stale != null) {
                return stale;
            }
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "营收趋势取数失败: " + e.getMessage());
        }
    }

    @Override
    public MetricValueHealthVO health() {
        boolean configured = client.isConfigured();
        Long expireAt = client.tokenExpireAtMillis();
        boolean expired = client.isTokenExpired();
        LocalDateTime expiresAt = expireAt == null ? null
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(expireAt), ZoneId.systemDefault());
        String message;
        boolean upstreamOk = false;
        if (!configured) {
            message = "token 未配置";
        } else if (expired) {
            message = "token 已过期";
        } else {
            upstreamOk = client.probe();
            message = upstreamOk ? "正常" : "上游不可用";
        }
        return MetricValueHealthVO.builder()
                .configured(configured)
                .tokenExpired(expired)
                .tokenExpiresAt(expiresAt)
                .upstreamOk(upstreamOk)
                .message(message)
                .checkedAt(LocalDateTime.now())
                .build();
    }

    private List<MetricValueVO> map(List<String> codes, NewEnergyShaanxiClient.HomeMetrics m) {
        LocalDateTime now = LocalDateTime.now();
        List<MetricValueVO> result = new ArrayList<>();
        for (String code : codes) {
            switch (code) {
                case "NE_YEAR_REVENUE" -> result.add(value("NE_YEAR_REVENUE", "年度累计收益",
                        m.yearRevenue(), "万元", m.yearSub(), now));
                case "NE_MONTH_REVENUE" -> result.add(value("NE_MONTH_REVENUE", "本月累计收益",
                        m.monthRevenue(), "万元", m.monthSub(), now));
                case "NE_MONTH_ELECTRIC" -> result.add(value("NE_MONTH_ELECTRIC", "本月累计发电量",
                        m.monthElectric(), "MWh", m.monthElectricSub(), now));
                case "NE_MONTH_PRICE" -> result.add(value("NE_MONTH_PRICE", "本月累计加权均价",
                        m.monthPrice(), "元/MWh", m.monthPriceSub(), now));
                default -> {
                    // 未知 code 跳过，避免一个错误拖垮整批
                }
            }
        }
        return result;
    }

    private List<MetricValueVO> read(String key, boolean stale) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null || json.isBlank()) {
                return null;
            }
            List<MetricValueVO> list = objectMapper.readValue(json,
                    new TypeReference<List<MetricValueVO>>() {
                    });
            if (stale) {
                list.forEach(v -> v.setStale(true));
            }
            return list;
        } catch (Exception e) {
            log.warn("指标缓存读取失败 key={}: {}", key, e.getMessage());
            safeDelete(key);
            return null;
        }
    }

    private void write(String key, List<MetricValueVO> values) {
        try {
            String json = objectMapper.writeValueAsString(values);
            ValueOperations<String, String> ops = redis.opsForValue();
            ops.set(key, json, FRESH_TTL);
            ops.set(staleKey(key), json, STALE_TTL);
        } catch (Exception e) {
            log.warn("指标缓存写入失败 key={}: {}", key, e.getMessage());
        }
    }

    private MetricTrendVO readTrend(String key, boolean stale) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null || json.isBlank()) {
                return null;
            }
            MetricTrendVO value = objectMapper.readValue(json, MetricTrendVO.class);
            if (stale) {
                value.setStale(true);
            }
            return value;
        } catch (Exception e) {
            log.warn("营收趋势缓存读取失败 key={}: {}", key, e.getMessage());
            safeDelete(key);
            return null;
        }
    }

    private void writeTrend(String key, MetricTrendVO value) {
        try {
            String json = objectMapper.writeValueAsString(value);
            ValueOperations<String, String> ops = redis.opsForValue();
            ops.set(key, json, FRESH_TTL);
            ops.set(staleKey(key), json, STALE_TTL);
        } catch (Exception e) {
            log.warn("营收趋势缓存写入失败 key={}: {}", key, e.getMessage());
        }
    }

    private void safeDelete(String key) {
        try {
            redis.delete(key);
        } catch (Exception ignored) {
            // Redis 不可用时不阻塞主流程
        }
    }

    private String resolveDate(String nowSubDate) {
        return nowSubDate == null || nowSubDate.isBlank()
                ? LocalDate.now().minusDays(1).toString() : nowSubDate;
    }

    private String key(String nowSubDate, List<String> codes) {
        return KEY_PREFIX + nowSubDate + ":" + String.join(",", codes);
    }

    private String trendKey(String nowSubDate) {
        return KEY_PREFIX + "trend:" + nowSubDate;
    }

    private String staleKey(String key) {
        return key + ":stale";
    }

    private MetricValueVO value(String code, String name, String value, String unit,
                                String change, LocalDateTime asOf) {
        return MetricValueVO.builder()
                .code(code).name(name).value(value).unit(unit)
                .change(change).source(SOURCE).stale(false).asOf(asOf)
                .build();
    }
}

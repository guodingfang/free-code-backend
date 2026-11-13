package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.ne.NewEnergyShaanxiClient;
import com.free.knowledge.model.dto.MetricValuesDTO;
import com.free.knowledge.model.vo.MetricValueVO;
import com.free.knowledge.service.MetricValueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class MetricValueServiceImpl implements MetricValueService {

    private static final String SOURCE = "newEnergyShaanxi";
    private static final Set<String> SUPPORTED = Set.of(
            "NE_YEAR_REVENUE", "NE_MONTH_REVENUE", "NE_MONTH_ELECTRIC", "NE_MONTH_PRICE");

    private final NewEnergyShaanxiClient client;

    @Override
    public List<MetricValueVO> values(MetricValuesDTO dto) {
        List<String> codes = dto.getCodes() == null || dto.getCodes().isEmpty()
                ? new ArrayList<>(SUPPORTED) : dto.getCodes();
        if (codes.stream().noneMatch(SUPPORTED::contains)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "没有可识别的指标 code");
        }
        NewEnergyShaanxiClient.HomeMetrics metrics;
        try {
            metrics = client.fetchHome(dto.getNowSubDate());
        } catch (Exception e) {
            log.warn("newEnergyShaanxi 指标取数失败: {}", e.getMessage());
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "指标取数失败: " + e.getMessage());
        }
        LocalDateTime now = LocalDateTime.now();
        List<MetricValueVO> result = new ArrayList<>();
        for (String code : codes) {
            switch (code) {
                case "NE_YEAR_REVENUE" -> result.add(value("NE_YEAR_REVENUE", "年度累计收益",
                        metrics.yearRevenue(), "万元", metrics.yearSub(), now));
                case "NE_MONTH_REVENUE" -> result.add(value("NE_MONTH_REVENUE", "本月累计收益",
                        metrics.monthRevenue(), "万元", metrics.monthSub(), now));
                case "NE_MONTH_ELECTRIC" -> result.add(value("NE_MONTH_ELECTRIC", "本月累计发电量",
                        metrics.monthElectric(), "MWh", metrics.monthElectricSub(), now));
                case "NE_MONTH_PRICE" -> result.add(value("NE_MONTH_PRICE", "本月累计加权均价",
                        metrics.monthPrice(), "元/MWh", metrics.monthPriceSub(), now));
                default -> {
                    // 未知 code 跳过，避免一个错误拖垮整批
                }
            }
        }
        return result;
    }

    private MetricValueVO value(String code, String name, String value, String unit,
                                String change, LocalDateTime asOf) {
        return MetricValueVO.builder()
                .code(code).name(name).value(value).unit(unit)
                .change(change).source(SOURCE).stale(false).asOf(asOf)
                .build();
    }
}

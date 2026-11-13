package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.client.ne.NewEnergyShaanxiClient;
import com.free.knowledge.model.dto.MetricValuesDTO;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MetricValueServiceImplTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void mapsHomeMetricsToCodes() {
        NewEnergyShaanxiClient client = mock(NewEnergyShaanxiClient.class);
        when(client.fetchHome("2026-11-12")).thenReturn(new NewEnergyShaanxiClient.HomeMetrics(
                "17727.895", "5.177", "161.772", "320.00",
                "172.60", "-99.59", "-99.54", "-10.29"));
        MetricValueServiceImpl service = new MetricValueServiceImpl(client, redisWithMiss(), objectMapper);
        MetricValuesDTO dto = new MetricValuesDTO();
        dto.setCodes(List.of("NE_YEAR_REVENUE", "NE_MONTH_PRICE"));
        dto.setNowSubDate("2026-11-12");

        var values = service.values(dto);

        assertThat(values).hasSize(2);
        assertThat(values).filteredOn(v -> "NE_YEAR_REVENUE".equals(v.getCode()))
                .first().extracting("value").isEqualTo("17727.895");
        assertThat(values).filteredOn(v -> "NE_MONTH_PRICE".equals(v.getCode()))
                .first().extracting("unit").isEqualTo("元/MWh");
        verify(client).fetchHome("2026-11-12");
    }

    @Test
    void returnsStaleCacheWhenUpstreamFails() throws Exception {
        NewEnergyShaanxiClient client = mock(NewEnergyShaanxiClient.class);
        when(client.fetchHome("2026-11-12")).thenThrow(new IllegalStateException("expired"));
        String staleJson = objectMapper.writeValueAsString(List.of(
                com.free.knowledge.model.vo.MetricValueVO.builder()
                        .code("NE_YEAR_REVENUE").name("年度累计收益")
                        .value("17727.895").unit("万元").stale(false).build()));
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenReturn(null, staleJson);

        MetricValueServiceImpl service = new MetricValueServiceImpl(client, redis, objectMapper);
        MetricValuesDTO dto = new MetricValuesDTO();
        dto.setCodes(List.of("NE_YEAR_REVENUE"));
        dto.setNowSubDate("2026-11-12");

        var values = service.values(dto);

        assertThat(values).hasSize(1);
        assertThat(values.get(0).getStale()).isTrue();
    }

    @SuppressWarnings("unchecked")
    private StringRedisTemplate redisWithMiss() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenReturn(null);
        return redis;
    }
}

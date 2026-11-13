package com.free.knowledge.service.impl;

import com.free.knowledge.client.ne.NewEnergyShaanxiClient;
import com.free.knowledge.model.dto.MetricValuesDTO;
import com.free.knowledge.service.MetricValueService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MetricValueServiceImplTest {

    @Test
    void mapsHomeMetricsToCodes() {
        NewEnergyShaanxiClient client = mock(NewEnergyShaanxiClient.class);
        when(client.fetchHome("2026-11-12")).thenReturn(new NewEnergyShaanxiClient.HomeMetrics(
                "17727.895", "5.177", "161.772", "320.00",
                "172.60", "-99.59", "-99.54", "-10.29"));
        MetricValueServiceImpl service = new MetricValueServiceImpl(client);
        MetricValuesDTO dto = new MetricValuesDTO();
        dto.setCodes(List.of("NE_YEAR_REVENUE", "NE_MONTH_PRICE"));
        dto.setNowSubDate("2026-11-12");

        var values = service.values(dto);

        assertThat(values).hasSize(2);
        assertThat(values.get(0).getValue()).isEqualTo("17727.895");
        assertThat(values.get(1).getUnit()).isEqualTo("元/MWh");
        verify(client).fetchHome("2026-11-12");
    }
}

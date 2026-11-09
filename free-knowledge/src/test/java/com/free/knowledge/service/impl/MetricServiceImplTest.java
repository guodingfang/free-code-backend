package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.page.DataSourceMetaClient;
import com.free.knowledge.client.page.MetaResolution;
import com.free.knowledge.convert.MetricConverter;
import com.free.knowledge.mapper.RqMetricDataSourceMapper;
import com.free.knowledge.mapper.RqMetricMapper;
import com.free.knowledge.model.dto.MetricCreateDTO;
import com.free.knowledge.model.dto.MetricDataSourceLinkDTO;
import com.free.knowledge.model.dto.MetricUpdateDTO;
import com.free.knowledge.model.entity.RqMetric;
import com.free.knowledge.model.entity.RqMetricDataSource;
import com.free.knowledge.model.vo.MetricDataSourceVO;
import com.free.knowledge.model.vo.MetricVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MetricServiceImplTest {

    @Mock
    private RqMetricMapper metricMapper;

    @Mock
    private RqMetricDataSourceMapper metricDataSourceMapper;

    @Mock
    private DataSourceMetaClient dataSourceMetaClient;

    /** 用真实的 MapStruct 实现，断言仍需覆盖映射后的字段 */
    @Spy
    private MetricConverter metricConverter = Mappers.getMapper(MetricConverter.class);

    @InjectMocks
    private MetricServiceImpl metricService;

    @Test
    void createNormalizesCodeAndDefaults() {
        when(metricMapper.selectCount(any())).thenReturn(0L);

        MetricCreateDTO dto = new MetricCreateDTO();
        dto.setCode(" m001 ");
        dto.setName("中长期贷款余额");
        dto.setDimensions(List.of("region", " ", "region", "month"));

        MetricVO result = metricService.create(dto, 1L, "tester");

        ArgumentCaptor<RqMetric> captor = ArgumentCaptor.forClass(RqMetric.class);
        verify(metricMapper).insert(captor.capture());
        RqMetric saved = captor.getValue();
        assertThat(saved.getCode()).isEqualTo("M001");
        assertThat(saved.getCalcMode()).isEqualTo("remote");
        assertThat(saved.getStatus()).isEqualTo("active");
        assertThat(saved.getDimensions()).containsExactly("region", "month");
        assertThat(saved.getOwnerId()).isEqualTo(1L);
        assertThat(saved.getOwnerName()).isEqualTo("tester");
        assertThat(result.getCode()).isEqualTo("M001");
    }

    @Test
    void updateRejectsCodeChange() {
        RqMetric existing = new RqMetric();
        existing.setId(10L);
        existing.setCode("M001");
        existing.setName("旧名称");
        existing.setStatus("active");
        when(metricMapper.selectById(10L)).thenReturn(existing);

        MetricUpdateDTO dto = new MetricUpdateDTO();
        dto.setId(10L);
        dto.setCode("M002");
        dto.setName("新名称");

        assertThatThrownBy(() -> metricService.update(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不可修改")
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ResultCode.PARAM_ERROR.getCode());
        verify(metricMapper, never()).updateById(any());
    }

    @Test
    void updateWithoutStatusKeepsArchivedStatus() {
        RqMetric existing = new RqMetric();
        existing.setId(10L);
        existing.setCode("M001");
        existing.setName("旧名称");
        existing.setStatus("archived");
        when(metricMapper.selectById(10L)).thenReturn(existing);

        MetricUpdateDTO dto = new MetricUpdateDTO();
        dto.setId(10L);
        dto.setCode("m001");
        dto.setName("新名称");

        metricService.update(dto);

        assertThat(existing.getStatus()).isEqualTo("archived");
        verify(metricMapper).updateById(existing);
    }

    @Test
    void listDataSourcesBackfillsNameAndMarksMissing() {
        RqMetric metric = new RqMetric();
        metric.setId(10L);
        when(metricMapper.selectById(10L)).thenReturn(metric);

        RqMetricDataSource live = link(1L, 9001L, "prod");
        RqMetricDataSource sameSourceOtherEnv = link(2L, 9001L, "test");
        RqMetricDataSource gone = link(3L, 9002L, "prod");
        when(metricDataSourceMapper.selectList(any()))
                .thenReturn(List.of(live, sameSourceOtherEnv, gone));
        when(dataSourceMetaClient.resolve(9001L)).thenReturn(MetaResolution.ok(
                new DataSourceMetaClient.FetchedDataSource(9001L, "ds_live", "实时数据源")));
        when(dataSourceMetaClient.resolve(9002L)).thenReturn(MetaResolution.notFound());

        List<MetricDataSourceVO> result = metricService.listDataSources(10L);

        assertThat(result).hasSize(3);
        assertThat(result.get(0).getDataSourceName()).isEqualTo("实时数据源");
        assertThat(result.get(0).getDataSourceCode()).isEqualTo("ds_live");
        assertThat(result.get(0).getStale()).isFalse();
        assertThat(result.get(0).getStaleReason()).isNull();
        assertThat(result.get(1).getDataSourceName()).isEqualTo("实时数据源");
        assertThat(result.get(2).getStale()).isTrue();
        assertThat(result.get(2).getStaleReason()).isEqualTo("missing");
        // 同一数据源只调用一次 free-page
        verify(dataSourceMetaClient, times(1)).resolve(9001L);
    }

    private RqMetricDataSource link(Long id, Long dataSourceId, String env) {
        RqMetricDataSource link = new RqMetricDataSource();
        link.setId(id);
        link.setMetricId(10L);
        link.setDataSourceId(dataSourceId);
        link.setEnv(env);
        link.setStatus(1);
        return link;
    }

    @Test
    void bindRequiresDataSourceId() {
        MetricDataSourceLinkDTO dto = new MetricDataSourceLinkDTO();
        dto.setAction("bind");
        dto.setMetricId(10L);
        dto.setFieldMapping(Map.of("x", "month"));

        assertThatThrownBy(() -> metricService.bindDataSource(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("dataSourceId")
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ResultCode.PARAM_ERROR.getCode());
    }

    @Test
    void bindRejectsBlankMappingKey() {
        RqMetric metric = new RqMetric();
        metric.setId(10L);
        when(metricMapper.selectById(10L)).thenReturn(metric);

        MetricDataSourceLinkDTO dto = new MetricDataSourceLinkDTO();
        dto.setAction("bind");
        dto.setMetricId(10L);
        dto.setDataSourceId(9001L);
        dto.setFieldMapping(Map.of(" ", "month"));

        assertThatThrownBy(() -> metricService.bindDataSource(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("字段名不能为空");
    }
}

package com.free.knowledge.convert;

import com.free.knowledge.model.entity.ComponentContract;
import com.free.knowledge.model.entity.RqComponentCapability;
import com.free.knowledge.model.vo.ComponentCapabilityVO;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ComponentCapabilityConverterTest {

    private final ComponentCapabilityConverter converter =
            Mappers.getMapper(ComponentCapabilityConverter.class);

    @Test
    void detailFlattensContractIntoSixFields() {
        RqComponentCapability entity = new RqComponentCapability();
        entity.setId(1L);
        entity.setType("LineChart");
        entity.setName("折线图");
        entity.setChildTypes(List.of("ChartTitle"));
        entity.setContract(contract());

        ComponentCapabilityVO vo = converter.toVO(entity);

        assertThat(vo.getId()).isEqualTo(1L);
        assertThat(vo.getType()).isEqualTo("LineChart");
        assertThat(vo.getPropsSchema()).containsKey("xField");
        assertThat(vo.getEventsSchema()).containsKey("click");
        assertThat(vo.getSlotsSchema()).containsKey("title");
        assertThat(vo.getBindingSchema()).containsKey("dataSource");
        assertThat(vo.getStyleDefaults()).containsEntry("height", 300);
        assertThat(vo.getExamples()).hasSize(1);
        assertThat(vo.getChildTypes()).containsExactly("ChartTitle");
    }

    @Test
    void detailIsNullSafeWhenContractMissing() {
        RqComponentCapability entity = new RqComponentCapability();
        entity.setType("Container");

        ComponentCapabilityVO vo = converter.toVO(entity);

        assertThat(vo.getPropsSchema()).isNull();
        assertThat(vo.getEventsSchema()).isNull();
        assertThat(vo.getSlotsSchema()).isNull();
        assertThat(vo.getBindingSchema()).isNull();
        assertThat(vo.getStyleDefaults()).isNull();
        assertThat(vo.getExamples()).isNull();
        assertThat(vo.getChildTypes()).isEmpty();
    }

    @Test
    void summaryNeverReturnsContractFields() {
        RqComponentCapability entity = new RqComponentCapability();
        entity.setType("LineChart");
        entity.setContract(contract());

        ComponentCapabilityVO vo = converter.toSummaryVO(entity);

        assertThat(vo.getType()).isEqualTo("LineChart");
        assertThat(vo.getPropsSchema()).isNull();
        assertThat(vo.getEventsSchema()).isNull();
        assertThat(vo.getSlotsSchema()).isNull();
        assertThat(vo.getBindingSchema()).isNull();
        assertThat(vo.getStyleDefaults()).isNull();
        assertThat(vo.getExamples()).isNull();
        assertThat(vo.getChildTypes()).isEmpty();
    }

    private ComponentContract contract() {
        ComponentContract contract = new ComponentContract();
        contract.setProps(Map.of("xField", Map.of("type", "string")));
        contract.setEvents(Map.of("click", Map.of("name", "click")));
        contract.setSlots(Map.of("title", Map.of()));
        contract.setBinding(Map.of("dataSource", Map.of()));
        contract.setStyleDefaults(Map.of("height", 300));
        contract.setExamples(List.of(Map.of("xField", "month")));
        return contract;
    }
}

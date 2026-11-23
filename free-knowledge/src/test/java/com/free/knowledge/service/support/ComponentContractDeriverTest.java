package com.free.knowledge.service.support;

import com.free.knowledge.model.entity.ComponentContract;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ComponentContractDeriverTest {

    private final ComponentContractDeriver deriver = new ComponentContractDeriver();

    @Test
    @SuppressWarnings("unchecked")
    void derivesPropsDefaultsAndBindingFromChartDescriptor() {
        Map<String, Object> schema = map(
                "attrs", List.of(
                        map("type", "Title", "label", "基础配置", "key", "basic"),
                        map("type", "Switch", "label", "缩放", "name", "showZoom"),
                        map("type", "function", "key", "dataField",
                                "rendererName", "ResponseFieldSelect",
                                "props", map("field", "dataField")),
                        map("type", "function", "key", "configField",
                                "rendererName", "ConfigFieldEditor",
                                "props", map("target", "chart")),
                        map("type", "function", "key", "gridEditor",
                                "rendererName", "ChartGridEditor")),
                "config", map(
                        "props", map(
                                "showZoom", true,
                                "dataField", "",
                                "grids", List.of()),
                        "style", map("height", "400px")));

        ComponentContract contract = deriver.derive(schema);

        assertThat(contract).isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> props = contract.getProps();
        // Title 只是分组标题，不产生属性；分组名落到后续属性上
        assertThat(props).doesNotContainKey("basic");
        assertThat(props.get("showZoom")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("type", "boolean")
                .containsEntry("control", "Switch")
                .containsEntry("group", "基础配置")
                .containsEntry("default", true);
        // 自定义编辑器 → 绑定标记 + 收录进 binding
        assertThat(props.get("dataField")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("type", "string")
                .containsEntry("binding", true);
        // ConfigFieldEditor 选的是「哪个字段承载显隐配置」，值是字段名 → string。
        // 早先错映射成 object，导致模型按说明正确写字符串反被判 PROP_TYPE（假告警）。
        assertThat(props.get("configField")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("type", "string")
                .containsEntry("binding", true);
        // 认不出的编辑器只标 opaque；能推断容器类型的给出类型，但不猜内部结构
        assertThat(props.get("gridEditor")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("opaque", true)
                .containsEntry("type", "array");
        // config.props 里有、attrs 没声明的键按默认值补类型
        assertThat(props.get("grids")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("type", "array")
                .containsEntry("control", "unknown");

        @SuppressWarnings("unchecked")
        Map<String, Object> dataSource = (Map<String, Object>) contract.getBinding().get("dataSource");
        assertThat(dataSource).containsEntry("fieldSource", "contract.responseData");
        assertThat(dataSource.get("fields")).asList().containsExactly("dataField");
        assertThat(dataSource.get("config")).asList()
                .anySatisfy(item -> assertThat((Map<String, Object>) item)
                        .containsEntry("prop", "configField")
                        .containsEntry("target", "chart"));
        assertThat(contract.getStyleDefaults()).containsEntry("height", "400px");
    }

    @Test
    void flattensNestedNamePathsAndKeepsSelectOptions() {
        Map<String, Object> schema = map(
                "attrs", List.of(
                        map("type", "Title", "label", "基础配置", "key", "basic"),
                        map("type", "Select", "label", "尺寸", "name", List.of("formWrap", "size"),
                                "props", map("options", List.of(
                                        map("label", "默认", "value", ""),
                                        map("label", "大", "value", "large")))),
                        map("type", "Switch", "label", "可清空", "name", List.of("formWrap", "clearable"))),
                "config", map("props", map("formWrap", map(
                        "size", "",
                        "clearable", true))));

        ComponentContract contract = deriver.derive(schema);

        @SuppressWarnings("unchecked")
        Map<String, Object> props = contract.getProps();
        assertThat(props).containsKeys("formWrap.size", "formWrap.clearable");
        assertThat(props.get("formWrap.size")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("type", "string")
                .containsEntry("control", "Select")
                .containsEntry("default", "");
        assertThat(((Map<?, ?>) props.get("formWrap.size")).get("enum"))
                .asList().containsExactly("", "large");
        assertThat(props.get("formWrap.clearable")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("type", "boolean")
                .containsEntry("default", true);
    }

    @Test
    void normalizesEventArrayAndNullsMissingSections() {
        Map<String, Object> schema = map(
                "attrs", List.of(map("type", "Switch", "label", "开关", "name", "enabled")),
                "config", map("props", map("enabled", false)),
                "events", List.of(map("value", "onChange", "name", "值变更事件")));

        ComponentContract contract = deriver.derive(schema);

        assertThat(contract.getEvents()).containsKey("onChange");
        assertThat(contract.getSlots()).isNull();
        assertThat(contract.getBinding()).isNull();
        assertThat(contract.getStyleDefaults()).isNull();
    }

    @Test
    void returnsNullWhenDescriptorIsEmpty() {
        assertThat(deriver.derive(null)).isNull();
        assertThat(deriver.derive(Map.of())).isNull();
        assertThat(deriver.derive(map("attrs", List.of()))).isNull();
    }

    private static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            result.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return result;
    }
}

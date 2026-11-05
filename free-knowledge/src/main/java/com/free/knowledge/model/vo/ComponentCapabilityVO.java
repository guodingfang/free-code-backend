package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Data
@Schema(description = "组件能力")
public class ComponentCapabilityVO {

    private Long id;

    @Schema(description = "组件 code，对应 PageSchema element.type")
    private String type;

    private String name;

    private String groupName;

    @Schema(description = "system / composite / business")
    private String source;

    @Schema(description = "语义描述，给模型看")
    private String semanticDesc;

    @Schema(description = "适用场景")
    private String useWhen;

    @Schema(description = "属性约束：点分路径 → {type, control, label, group, enum, default, binding, opaque}；"
            + "仅 detail 返回")
    private Map<String, Object> propsSchema;

    @Schema(description = "事件：事件名 → {name, payload}；描述符没有则为 null")
    private Map<String, Object> eventsSchema;

    @Schema(description = "具名插槽约束；描述符没有则为 null")
    private Map<String, Object> slotsSchema;

    @Schema(description = "数据绑定契约 {dataSource: {fields, config, fieldSource}}")
    private Map<String, Object> bindingSchema;

    @Schema(description = "config.style 默认值")
    private Map<String, Object> styleDefaults;

    @Schema(description = "完整的 props 示例")
    private List<Map<String, Object>> examples;

    @Schema(description = "允许包含的子组件类型")
    private List<String> childTypes;

    @Schema(description = "契约版本号（当前取组件版本）")
    private String schemaVersion;

    @Schema(description = "契约来源：registry / derived / manual")
    private String schemaSource;

    @Schema(description = "契约可信度；derived 为 0.3")
    private BigDecimal confidence;

    private LocalDateTime syncedAt;
}

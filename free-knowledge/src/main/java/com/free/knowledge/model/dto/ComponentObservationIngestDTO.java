package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 上报组件属性观测（由挖掘脚本从存量零错 PageSchema 聚合后提交）。
 * <p>
 * 每次上报是**增量**语义：服务端按 (componentType, propPath) upsert，
 * 覆盖式写入本次聚合结果（脚本每次都扫全量语料，因此覆盖比累加更准确，
 * 不会因为重复上报把样本数翻倍）。
 */
@Data
@Schema(description = "组件属性观测上报")
public class ComponentObservationIngestDTO {

    @NotEmpty
    @Schema(description = "观测条目")
    private List<Item> items;

    @Data
    @Schema(description = "单个属性的观测")
    public static class Item {

        @Schema(description = "组件类型，如 Title")
        private String componentType;

        @Schema(description = "属性路径，点分，如 labelWidth")
        private String propPath;

        @Schema(description = "取值类型分布，如 {\"integer\": 120, \"string\": 8}")
        private Map<String, Integer> typeCounts;

        @Schema(description = "该属性出现的页面数")
        private Integer sampleCount;

        @Schema(description = "契约声明的类型；用于立刻看出「声明 vs 实测」的偏差")
        private String declaredType;
    }
}

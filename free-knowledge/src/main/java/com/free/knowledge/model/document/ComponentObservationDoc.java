package com.free.knowledge.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 组件属性的真实观测（自成长的证据层）。
 * <p>
 * 来源：存量生成结果里「校验零错误」的 PageSchema（app 侧挖掘后上报）。
 * 每条记录一个 (组件类型, 属性路径) 的取值类型分布。
 * <p>
 * 为什么需要它：契约是「组件作者声明的」，观测是「模型实际写出来的」。
 * 两者矛盾时才知道该改契约还是该改提示词 —— 实测 {@code Title.level}
 * 契约写 string、枚举却是 [1..6] 数字，模型写整数被判错，这批假告警就是靠观测发现的。
 * <p>
 * 放 Mongo 而不是 MySQL：这是一份可随时重建的旁路统计，不值得为它加表和迁移脚本
 * （MySQL 初始化脚本有字典序陷阱，见 CLAUDE.md）。
 */
@Data
@Document(collection = "rq_component_observation")
@CompoundIndex(name = "uk_type_path", def = "{'componentType': 1, 'propPath': 1}", unique = true)
public class ComponentObservationDoc {

    @Id
    private String id;

    /** 组件类型（PageSchema element.type） */
    private String componentType;

    /** 属性路径，点分（如 labelWidth、size） */
    private String propPath;

    /**
     * 观测到的取值类型分布：{@code {"integer": 120, "string": 8}}。
     * 主类型 = 分布里的最大值。
     */
    private Map<String, Integer> typeCounts;

    /** 观测样本总数（该属性在多少份零错页面里出现过） */
    private int sampleCount;

    /** 契约里声明的类型（上报时由调用方带上，便于直接对比） */
    private String declaredType;

    /** 观测出的主类型（服务端按 typeCounts 归一，冗余存储便于查询） */
    private String dominantType;

    private LocalDateTime firstObservedAt;

    private LocalDateTime lastObservedAt;
}

package com.free.knowledge.model.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 组件机器可读契约（rq_component_capability.contract 的整体值）。
 * <p>
 * 与 free-page Mongo 里的组件描述符（{@code component_schemas.schema}，即前端 *Schema.ts 的
 * {@code {attrs, config, events, slots}}）不是同一个东西：
 * <ul>
 *   <li>描述符面向编辑器，描述「属性面板怎么画」——控件类型、中文 label、分组、默认值；</li>
 *   <li>本契约面向 AI 与校验器，描述「element.props 能填什么、怎么填」——字段路径、数据类型、
 *       取值范围、是否绑定数据源。</li>
 * </ul>
 * 契约由 {@code ComponentContractDeriver} 从描述符派生，四部分总是同时生成、同时替换，
 * 因此整体存一列而不是拆成四列，避免半新半旧和版本号归属不清。
 */
@Data
@Schema(description = "组件机器可读契约")
public class ComponentContract {

    /**
     * 属性约束。key 为点分路径（如 {@code formWrap.size}），value 为
     * {@code {path, type, control, label, group, enum, default, binding, opaque}}。
     */
    private Map<String, Object> props;

    /** 事件：事件名 → {name, payload}。描述符里没有就是 null，不造空对象。 */
    private Map<String, Object> events;

    /** 具名插槽：插槽名 → 子元素约束。描述符里没有就是 null。 */
    private Map<String, Object> slots;

    /**
     * 数据绑定契约：{@code {dataSource: {fields, config, fieldSource}}}。
     * 只收录能从描述符识别出的部分（ResponseFieldSelect / ConfigFieldEditor），
     * 识别不出的由人工或 registry 补。
     */
    private Map<String, Object> binding;

    /** config.style 的默认值，生成页面时可直接套用 */
    private Map<String, Object> styleDefaults;

    /** 完整 props 示例；P0 派生不出来，留给 registry 导入 */
    private List<Map<String, Object>> examples;
}

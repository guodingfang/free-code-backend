package com.free.knowledge.service;

import com.free.knowledge.model.dto.ComponentObservationIngestDTO;

import java.util.List;
import java.util.Map;

/**
 * 组件属性观测：自成长的证据层。
 * <p>
 * 契约是「声明的」，观测是「实际写出来的」。两者矛盾时才知道该改哪边。
 */
public interface ComponentObservationService {

    /** 增量上报（按 componentType + propPath 覆盖），返回写入条数 */
    Map<String, Object> ingest(ComponentObservationIngestDTO dto);

    /**
     * 契约与观测的偏差清单。
     * <p>
     * 只报「主类型与声明类型不一致且样本足够」的条目 —— 那才是值得动手的信号。
     */
    List<Map<String, Object>> conflicts(int minSamples, int limit);

    /** 观测总览（条数 / 覆盖组件数 / 有偏差的属性数），供看板显示「学到多少」 */
    Map<String, Object> stats();

    /**
     * 用观测结果修正「派生契约」里明显派错的类型。
     * <p>
     * 只改一类目标：**没有 enum 且声明为 string**、但模型实际几乎总是写数字/布尔的属性。
     * 这类类型纯粹是「由控件推断」猜出来的（Input → string），并没有权威依据；
     * 而带 enum 的属性其类型与枚举一致，是可信的，模型写错要改提示词而不是改契约。
     * <p>
     * 这是自纠错的关键一步：契约越接近真实，告警越少，而且不是靠放宽校验。
     */
    Map<String, Object> reconcile(int minSamples);
}

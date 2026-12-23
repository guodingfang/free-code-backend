package com.free.knowledge.service;

import com.free.knowledge.model.document.GenExemplarDoc;
import com.free.knowledge.model.dto.ExemplarListDTO;
import com.free.knowledge.model.vo.ExemplarVO;
import com.free.common.core.PageResult;

import java.util.List;
import java.util.Map;

/**
 * 生成范例池：把「零校验错误的历史产物」变成可检索的 few-shot 语料。
 * <p>
 * 为什么检索不走向量：范例的 key 是中文需求原文，而「相似需求」的判定
 * 靠的是业务词（营收/明细/趋势/排行）而不是语义距离。用 bigram 重叠 +
 * 元素类型 Jaccard + 质量分就能排出可用的顺序，且零额外依赖、结果可解释。
 * 向量检索是后续可选项，不是前提。
 */
public interface GenExemplarService {

    /** 批量入库（按 schemaHash 幂等），返回写入/跳过条数 */
    Map<String, Object> ingest(List<Map<String, Object>> items);

    /**
     * 按需求找相似范例。
     *
     * @param prompt   需求原文
     * @param moduleId 模块；非空时同模块优先
     * @param limit    最多几条
     * @return 按相关度降序；无足够相关时返回空（宁空勿错）
     */
    List<GenExemplarDoc> search(String prompt, Long moduleId, int limit);

    /** 池子概况：总数 / 覆盖模块 / 命中分布 */
    Map<String, Object> stats();

    /** 范例池列表（分页；不返回完整 schema，用于前端「范例池」浏览） */
    PageResult<ExemplarVO> list(ExemplarListDTO dto);

    /** 单条范例详情（含完整 PageSchema）；不存在时抛 1100 */
    ExemplarVO detail(String id);

    /** 启用或下架单条范例 */
    Map<String, Object> setEnabled(String id, boolean enabled);

    /**
     * 记录一次命中，便于观察「哪些范例真的在被使用」。
     * <p>
     * 失败不影响主流程（计数只是观测，不是业务数据）。
     */
    void markHit(GenExemplarDoc doc);
}

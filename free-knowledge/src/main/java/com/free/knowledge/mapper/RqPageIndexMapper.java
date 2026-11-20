package com.free.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.free.knowledge.model.entity.RqPageIndex;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface RqPageIndexMapper extends BaseMapper<RqPageIndex> {

    /**
     * 按需求原文检索参考页面（走 `ft_page_summary` 的 ngram 全文索引）。
     * <p>
     * 这是「参考页面」选样的唯一正确方式：需求是整句中文，
     * `LIKE '%整句%'` 必然 0 命中，于是旧实现退回「最近索引的 N 个」，
     * 等于每轮生成都给模型看几个与需求无关的页面 —— 那不是缺少帮助，而是主动误导。
     * <p>
     * 排序：全文相关度优先，其次结构丰富度（component_count），最后新鲜度。
     * 结构更完整的页面当示例参考价值更高。
     *
     * @param query    需求原文（已截断到安全长度）
     * @param moduleId 限定模块；为 null 时跨模块检索
     * @param limit    最多返回条数
     * @param minRatio 相关性门槛：丢弃低于「本次最高分 × minRatio」的候选（0 表示不过滤）
     * @return 按相关度降序的页面索引；无命中返回空列表（**不回退**到最近页面）
     */
    List<RqPageIndex> searchByFulltext(@Param("query") String query,
                                       @Param("moduleId") Long moduleId,
                                       @Param("limit") int limit,
                                       @Param("minRatio") double minRatio);
}

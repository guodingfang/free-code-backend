package com.free.knowledge.service;

import com.free.knowledge.model.dto.KnowledgeRetrieveDTO;
import com.free.knowledge.model.dto.KnowledgeSearchDTO;
import com.free.knowledge.model.vo.KnowledgeRetrieveVO;
import com.free.knowledge.model.vo.SearchResultVO;

public interface SearchService {

    /**
     * 知识检索：keyword（MySQL ngram FULLTEXT）或 hybrid（关键词 + 向量 RRF 融合）。
     * 默认不返回 confidential 文档（除非调用方显式指定密级）。
     */
    SearchResultVO search(KnowledgeSearchDTO dto);

    /**
     * 内部检索：在 {@link #search} 结果基础上返回截断后的正文，供 free-ai 构造上下文。
     * 只返回 active 文档、默认排除 confidential。
     */
    KnowledgeRetrieveVO retrieve(KnowledgeRetrieveDTO dto);
}

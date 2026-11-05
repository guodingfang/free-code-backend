package com.free.knowledge.service;

import com.free.knowledge.model.dto.KnowledgeSearchDTO;
import com.free.knowledge.model.vo.SearchResultVO;

public interface SearchService {

    /**
     * 关键词检索当前版本切块。P0 只做 MySQL ngram FULLTEXT，
     * 不返回 confidential 文档（除非调用方显式指定密级）。
     */
    SearchResultVO search(KnowledgeSearchDTO dto);
}

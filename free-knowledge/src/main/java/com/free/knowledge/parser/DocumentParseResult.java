package com.free.knowledge.parser;

import java.util.List;

/**
 * 解析结果：统一为规范 Markdown。
 *
 * @param markdown      规范 Markdown（入库、切块、重建索引都基于它）
 * @param format        原始格式
 * @param parserId      解析器标识（markdown/text/pdf/docx/confluence）
 * @param parserVersion 解析器版本；参与幂等 hash，解析规则变化时必须 bump
 * @param titleHint     标题线索（可空）
 * @param warnings      解析告警，仅用于日志，不直接返回给前端
 */
public record DocumentParseResult(
        String markdown,
        DocumentFormat format,
        String parserId,
        String parserVersion,
        String titleHint,
        List<String> warnings) {

    public DocumentParseResult {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}

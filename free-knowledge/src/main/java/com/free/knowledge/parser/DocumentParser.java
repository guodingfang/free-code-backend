package com.free.knowledge.parser;

/**
 * 文档解析器 SPI。
 * <p>
 * 实现只负责「输入 → 规范 Markdown」，不得查库、切块或调用 embedding。
 */
public interface DocumentParser {

    DocumentFormat format();

    String parserId();

    /** 参与幂等 hash；解析规则变化时必须提升 */
    String parserVersion();

    default int order() {
        return 0;
    }

    boolean supports(ParseInput input);

    DocumentParseResult parse(ParseInput input);
}

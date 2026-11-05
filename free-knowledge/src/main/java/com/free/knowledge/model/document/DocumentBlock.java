package com.free.knowledge.model.document;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Markdown 解析后的块（标题 / 段落 / 列表 / 表格 / 代码）。
 * <p>
 * 标题块只作为切块边界；正文块带上所属标题路径，供切块与引用展示。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DocumentBlock {

    public static final String TYPE_HEADING = "heading";
    public static final String TYPE_PARAGRAPH = "paragraph";
    public static final String TYPE_LIST = "list";
    public static final String TYPE_TABLE = "table";
    public static final String TYPE_CODE = "code";

    private String type;

    /** 仅标题块有值，1–6 */
    private int level;

    private String text;

    /** 所属标题路径，如 “2. 指标定义 > 2.1 合约电量” */
    private String headingPath;

    public boolean isHeading() {
        return TYPE_HEADING.equals(type);
    }

    public boolean isTable() {
        return TYPE_TABLE.equals(type);
    }
}

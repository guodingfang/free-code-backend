package com.free.knowledge.parser.support;

/**
 * 纯文本转 Markdown 的转义：只处理「行首会被误读为 Markdown 语法」的情况，
 * 不改动正文里的普通符号，避免把需求文档里的 *、|、# 全部打散。
 */
public final class MarkdownEscaper {

    private MarkdownEscaper() {
    }

    public static String escapeLineStart(String line) {
        if (line == null || line.isEmpty()) {
            return line;
        }
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
            i++;
        }
        if (i >= line.length()) {
            return line;
        }
        String indent = line.substring(0, i);
        String body = line.substring(i);

        if (body.startsWith("```")) {
            return indent + "\\" + body;
        }
        if (body.startsWith("#") || body.startsWith(">")) {
            return indent + "\\" + body;
        }
        if (body.startsWith("- ") || body.startsWith("* ") || body.startsWith("+ ")) {
            return indent + "\\" + body;
        }
        if (body.matches("^\\d{1,9}[.)]\\s.*")) {
            int dot = body.indexOf('.');
            int paren = body.indexOf(')');
            int marker = dot >= 0 && (paren < 0 || dot < paren) ? dot : paren;
            return indent + body.substring(0, marker) + "\\" + body.substring(marker);
        }
        if (body.matches("^([-*_])\\1{2,}\\s*$")) {
            return indent + "\\" + body;
        }
        return line;
    }
}

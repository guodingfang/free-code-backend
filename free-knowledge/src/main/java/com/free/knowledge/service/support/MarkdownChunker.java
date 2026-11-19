package com.free.knowledge.service.support;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.document.DocumentBlock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Markdown 切块。
 * <p>
 * 主单位是二/三级标题 section；超长 section 按段落窗口切，单段再按句子窗口切
 * （窗口间保留少量重叠）。表格整表保留，超长时按行切并重复表头。
 * 切块参数来自 {@code knowledge.chunk.*}，修改后应递增 CHUNKER_VERSION，
 * 让 contentHash 变化、触发重建。
 */
@Component
@RequiredArgsConstructor
public class MarkdownChunker {

    /** 切块器版本，参与 contentHash；切块规则变化时递增 */
    public static final String CHUNKER_VERSION = "chunk-v1";

    private final KnowledgeProperties properties;
    private final ChunkTypeClassifier classifier;

    public List<ChunkDraft> chunk(String docTitle, List<DocumentBlock> blocks) {
        List<Section> sections = buildSections(docTitle, blocks);
        List<ChunkDraft> drafts = new ArrayList<>();
        int[] sequence = {1};

        for (Section section : sections) {
            StringBuilder buffer = new StringBuilder();
            // [start, end]；null 表示当前 buffer 还没碰到带页码的块
            Integer[] pageRange = {null, null};
            for (DocumentBlock block : section.blocks) {
                Integer blockPage = block.getPageNo();
                // 跨页先把上一页的内容结算掉：保证每个切块的页码区间是精确的，
                // 而不是"这一段横跨 3 页"的近似值
                if (blockPage != null && pageRange[0] != null
                        && !blockPage.equals(pageRange[0])) {
                    flushText(section.headingPath, buffer, pageRange, drafts, sequence);
                }
                if (block.isTable()) {
                    flushText(section.headingPath, buffer, pageRange, drafts, sequence);
                    for (String tableChunk : splitTable(block.getText())) {
                        addDraft(drafts, sequence, section.headingPath, tableChunk, true,
                                blockPage, blockPage);
                    }
                } else {
                    if (!buffer.isEmpty()) {
                        buffer.append("\n\n");
                    }
                    buffer.append(block.getText().trim());
                    if (blockPage != null) {
                        if (pageRange[0] == null) {
                            pageRange[0] = blockPage;
                        }
                        pageRange[1] = blockPage;
                    }
                }
            }
            flushText(section.headingPath, buffer, pageRange, drafts, sequence);
        }
        return drafts;
    }

    private List<Section> buildSections(String docTitle, List<DocumentBlock> blocks) {
        List<Section> sections = new ArrayList<>();
        Section current = new Section(docTitle == null ? "" : docTitle.trim());
        for (DocumentBlock block : blocks) {
            if (block.isHeading()) {
                if (!current.blocks.isEmpty()) {
                    sections.add(current);
                }
                current = new Section(block.getHeadingPath() == null ? "" : block.getHeadingPath());
            } else if (block.getText() != null && !block.getText().isBlank()) {
                current.blocks.add(block);
            }
        }
        if (!current.blocks.isEmpty()) {
            sections.add(current);
        }
        return sections;
    }

    private void flushText(String headingPath, StringBuilder buffer, Integer[] pageRange,
                           List<ChunkDraft> drafts, int[] sequence) {
        String body = buffer.toString().trim();
        buffer.setLength(0);
        Integer pageStart = pageRange[0];
        Integer pageEnd = pageRange[1];
        pageRange[0] = null;
        pageRange[1] = null;
        if (body.isEmpty()) {
            return;
        }
        for (String window : splitText(body)) {
            addDraft(drafts, sequence, headingPath, window, false, pageStart, pageEnd);
        }
    }

    private void addDraft(List<ChunkDraft> drafts, int[] sequence, String headingPath,
                          String rawText, boolean table, Integer pageStart, Integer pageEnd) {
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) {
            return;
        }
        int hardLimit = properties.getChunk().getMaxChunkChars();
        if (hardLimit > 0 && text.length() > hardLimit) {
            text = text.substring(0, hardLimit);
        }
        String type = classifier.classify(headingPath, text, table);
        drafts.add(new ChunkDraft(sequence[0]++, headingPath == null ? "" : headingPath, text,
                type, pageStart, pageEnd));
    }

    /**
     * 把一段正文切成不超过 maxSize 的窗口。段落边界优先，单段超长再按句子切。
     */
    List<String> splitText(String body) {
        KnowledgeProperties.Chunk config = properties.getChunk();
        int max = Math.max(100, config.getMaxSize());
        int min = Math.max(0, config.getMinSize());
        int overlap = Math.max(0, Math.min(config.getOverlap(), max / 3));

        String text = body.trim();
        if (text.length() <= max) {
            return List.of(text);
        }

        List<String> windows = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String raw : text.split("\\n{2,}")) {
            String paragraph = raw.trim();
            if (paragraph.isEmpty()) {
                continue;
            }
            if (paragraph.length() > max) {
                flush(current, windows);
                splitLongParagraph(paragraph, max, overlap, windows);
            } else {
                if (current.length() > 0 && current.length() + 2 + paragraph.length() > max) {
                    flush(current, windows);
                }
                if (current.length() > 0) {
                    current.append("\n\n");
                }
                current.append(paragraph);
            }
        }
        flush(current, windows);
        mergeSmall(windows, max, min);
        return windows;
    }

    private void splitLongParagraph(String paragraph, int max, int overlap, List<String> out) {
        StringBuilder current = new StringBuilder();
        for (String raw : paragraph.split("(?<=[。！？；;!?])|\\n")) {
            String sentence = raw.trim();
            if (sentence.isEmpty()) {
                continue;
            }
            if (sentence.length() > max) {
                flush(current, out);
                hardSplit(sentence, max, out);
                continue;
            }
            if (current.length() > 0 && current.length() + sentence.length() > max) {
                String done = current.toString().trim();
                if (!done.isEmpty()) {
                    out.add(done);
                }
                current.setLength(0);
                // 只有新句子还能放进窗口时才带重叠，避免重叠把窗口撑爆
                if (overlap > 0 && done.length() > overlap && overlap + sentence.length() < max) {
                    current.append(done.substring(done.length() - overlap));
                }
            }
            current.append(sentence);
        }
        flush(current, out);
    }

    private void hardSplit(String text, int max, List<String> out) {
        for (int start = 0; start < text.length(); start += max) {
            out.add(text.substring(start, Math.min(start + max, text.length())).trim());
        }
    }

    /**
     * 超长表格按行切分，每个子块重复表头与分隔行，保证单独看表头仍有语义。
     */
    List<String> splitTable(String tableText) {
        String table = tableText == null ? "" : tableText.trim();
        int max = Math.max(100, properties.getChunk().getMaxSize());
        if (table.length() <= max) {
            return List.of(table);
        }

        String[] lines = table.split("\\R");
        if (lines.length <= 2) {
            List<String> out = new ArrayList<>();
            hardSplit(table, max, out);
            return out;
        }

        String header = lines[0];
        boolean hasSeparator = lines[1].matches("^\\s*\\|?\\s*:?-{3,}.*");
        String separator = hasSeparator ? lines[1] : null;
        int start = hasSeparator ? 2 : 1;

        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder(header);
        if (separator != null) {
            current.append("\n").append(separator);
        }
        int rows = 0;
        for (int i = start; i < lines.length; i++) {
            String row = lines[i];
            if (current.length() + 1 + row.length() > max && rows > 0) {
                out.add(current.toString());
                current = new StringBuilder(header);
                if (separator != null) {
                    current.append("\n").append(separator);
                }
                rows = 0;
            }
            current.append("\n").append(row);
            rows++;
        }
        if (!current.isEmpty()) {
            out.add(current.toString());
        }
        return out;
    }

    private void flush(StringBuilder current, List<String> out) {
        String value = current.toString().trim();
        if (!value.isEmpty()) {
            out.add(value);
        }
        current.setLength(0);
    }

    private void mergeSmall(List<String> windows, int max, int min) {
        if (min <= 0 || windows.size() <= 1) {
            return;
        }
        boolean merged = true;
        while (merged) {
            merged = false;
            for (int i = 1; i < windows.size(); i++) {
                String previous = windows.get(i - 1);
                String current = windows.get(i);
                if (current.length() < min && previous.length() + 2 + current.length() <= max) {
                    windows.set(i - 1, previous + "\n\n" + current);
                    windows.remove(i);
                    merged = true;
                    break;
                }
            }
        }
    }

    private static final class Section {
        private final String headingPath;
        private final List<DocumentBlock> blocks = new ArrayList<>();

        private Section(String headingPath) {
            this.headingPath = headingPath;
        }
    }

    /**
     * 切块草稿。
     *
     * @param pageStart 起始页（1 起）；非 OCR 文档为 null
     * @param pageEnd   结束页；跨页块取最大值
     */
    public record ChunkDraft(int chunkNo, String headingPath, String text, String chunkType,
                             Integer pageStart, Integer pageEnd) {
    }
}

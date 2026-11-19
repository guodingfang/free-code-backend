package com.free.knowledge.model.command;

import java.util.List;

/**
 * 创建「暂存文档」（status=draft、currentVersion=0）的命令。
 * <p>
 * 异步 OCR 需要先有 documentId 才能把任务与文档关联、才能让前端轮询；
 * 但正文要等 OCR 跑完才有。所以先把元数据落库，正文稍后由
 * {@code importMarkdown} 以「追加版本」的方式补齐 —— 这条路径与同步导入完全一致，
 * 不另造一套入库逻辑。
 */
public record DocumentStagingCommand(
        String title,
        Long moduleId,
        String docType,
        List<String> tags,
        String sensitivity,
        String sourceType,
        String sourceRef,
        String sourceSpace,
        String sourceVersion) {
}

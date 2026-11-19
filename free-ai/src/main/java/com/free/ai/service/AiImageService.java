package com.free.ai.service;

import com.free.ai.model.document.AiImageDoc;

import java.util.List;
import java.util.Map;

/**
 * AI 参考图：上传、读取、转成上游多模态 content。
 * <p>
 * 安全语义：所有读取都必须按 {@code userId} 过滤；查不到统一抛「图片不存在或已过期」，
 * 不区分「不存在」与「不属于你」，避免被用来探测他人图片 id。
 */
public interface AiImageService {

    boolean isEnabled();

    /**
     * 保存一张参考图。
     *
     * @throws com.free.common.exception.BusinessException 1200 功能关闭；1001 格式/大小/像素超限
     */
    AiImageDoc upload(byte[] content, String filename, String contentType, Long userId);

    /** 取元数据；不存在或非本人返回空 */
    AiImageDoc findOwned(String imageId, Long userId);

    /**
     * 取二进制内容；不存在/非本人/已过期返回空。
     * <p>给 {@code GET /api/ai/images/raw} 用。
     */
    byte[] loadBytes(String imageId, Long userId);

    /**
     * 把 imageIds 转成上游 content array 里的图片片段。
     * <p>
     * 行为约定：
     * <ul>
     *   <li>{@code imageIds} 为空 → 返回空列表（调用方走纯文本老路径）；</li>
     *   <li>功能关闭 → 返回空列表并记 warning，不抛异常（降级而非失败）；</li>
     *   <li>超过 {@code max-count} 或图片不存在 → 抛 1001 / 1100（这些是调用方明确的意图错误）。</li>
     * </ul>
     */
    List<Map<String, Object>> contentParts(List<String> imageIds, Long userId);

    /**
     * 把已经组装好的 messages 里**最后一条 user 消息**替换成多模态版本。
     * <p>
     * 为什么在 service 层做而不是场景里：{@code buildMessages} 的签名没有 userId，
     * 而图片必须按 userId 校验归属。在这里做只需改 2 处调用方，
     * 不必给 {@code AiSceneHandler} 接口和它的 4 个实现都加参数。
     * <p>
     * {@code imageIds} 为空时原样返回（零行为变化）。
     */
    List<com.free.ai.client.chat.ChatMessage> decorate(
            List<com.free.ai.client.chat.ChatMessage> messages, List<String> imageIds, Long userId);
}

package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * AI 参考图元数据（Mongo {@code ai_images}，二进制在 GridFS bucket {@code ai_images}）。
 * <p>
 * ⚠️ 这不是物料库的素材：它只给模型看（理解需求 / 布局 / 文案），
 * <ul>
 *   <li>7 天 TTL 自动过期；</li>
 *   <li>仅 {@code userId} 本人可见；</li>
 *   <li><b>永远不进 PageSchema</b> —— imageId 只在请求参数里出现，
 *       写进页面会变成指向失效资源的坏引用。物料系统将来用独立集合 + 独立 bucket。</li>
 * </ul>
 */
@Data
@Document(collection = "ai_images")
public class AiImageDoc {

    @Id
    private String id;

    /** ACL 唯一依据：所有读取都必须按它过滤 */
    private Long userId;

    private String filename;

    private String contentType;

    private Long size;

    /** 内容摘要；将来物料系统若要搬运此图，可据此比对，无需改本表 */
    private String sha256;

    private Integer width;

    private Integer height;

    /** GridFS bucket ai_images 中的文件 id */
    private String gridFsId;

    private LocalDateTime createdAt;

    /** TTL 索引字段，过期后由 Mongo 自动清理 */
    private LocalDateTime expiresAt;
}

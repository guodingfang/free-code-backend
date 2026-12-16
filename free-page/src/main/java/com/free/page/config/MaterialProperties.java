package com.free.page.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 页面物料库配置。
 * <p>
 * 物料二进制存放在 free_page Mongo 的 GridFS（默认 bucket {@code page_materials}），
 * 与 AI 参考图（free_ai / ai_images）彻底分开：物料永久保存，参考图 7 天 TTL。
 */
@Data
@Component
@ConfigurationProperties(prefix = "page.material")
public class MaterialProperties {

    /** 物料功能总开关；关闭后上传/管理接口返回 1200，静态资源仍可读取（避免已有页面裂图）。 */
    private boolean enabled = true;

    /** GridFS bucket，默认 page_materials */
    private String bucket = "page_materials";

    /** 单个物料字节上限，默认 10MB */
    private long maxBytes = 10L * 1024 * 1024;

    /** 位图宽高乘积上限，防止超大图片拖垮内存 */
    private long maxPixels = 40_000_000L;

    /**
     * 对外资源 URL 前缀；为空时返回相对路径 {@code /api/materials/asset?key=...}。
     * 接入 CDN 或独立域名时配成 {@code https://static.example.com}。
     */
    private String publicBaseUrl = "";
}

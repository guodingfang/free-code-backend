package com.free.knowledge.service;

import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.model.vo.OcrStatusVO;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * OCR 编排：页图渲染 → 调用引擎 → 页级结果。
 * <p>
 * 只做「文档 → 图 → 文本」这一段；Markdown 组装、切块、入库、版本与 hash
 * 仍由解析器与 {@code DocumentService.importMarkdown} 负责，避免出现第二套入库链路。
 */
public interface OcrService {

    /** OCR 可用（开关打开 + 配置了 base-url）；不可用时调用方应返回 1203 */
    boolean isConfigured();

    /** 可用性探测（带缓存），供 {@code GET /documents/ocr/status} */
    OcrStatusVO status();

    /**
     * 识别单张图片。
     *
     * @param image  图片字节（png/jpeg/bmp/tiff），调用方保证魔数已校验
     * @param pageNo 页码，从 1 开始
     * @throws com.free.common.exception.BusinessException 1001 超限/损坏，1203 未配置，1204 上游失败
     */
    OcrPage recognizeImage(byte[] image, int pageNo);

    /**
     * 逐页渲染 PDF 后识别。
     *
     * @param progress 每完成一页回调 (已完成页数, 总页数)，可为 null
     * @throws com.free.common.exception.BusinessException 1001 加密/超限/损坏，1203，1204
     */
    List<OcrPage> recognizePdf(byte[] pdf, BiConsumer<Integer, Integer> progress);

    /**
     * 参与 {@code ContentHash} 的解析器版本。
     * <p>
     * 形如 {@code ocr-v1-1a2b3c4d}，由引擎/模型/DPI/语言派生：换引擎或改参数会自动产生新版本，
     * 旧版本内容仍可读。长度受 {@code rq_document_version.parser_version} 的 32 字符限制。
     */
    String parserVersion(String parserId);

    /**
     * 把页级结果拼成规范 Markdown。
     * <p>
     * 页标记（{@code <!-- page:N -->}）由 {@code knowledge.ocr.page-markers} 控制，
     * 默认关闭；P2 与 chunk 页范围一起打开，解析层即可按页切块。
     */
    String markdown(List<OcrPage> pages);

    /**
     * 渲染 PDF 的指定页为 JPEG，供「原页图预览」使用。
     * <p>
     * 与识别共用同一套 DPI / 像素上限校验：前端拿到的图和 OCR 看到的图是同一张，
     * 避免「图上是 A、引用说 B」。
     *
     * @param pageNo 1 起
     * @throws com.free.common.exception.BusinessException 1001 页码越界 / 加密 / 损坏
     */
    byte[] renderPage(byte[] pdf, int pageNo);

    /** 同步返回的最大页数；超过时解析器给出可执行的提示 */
    int maxSyncPages();

    /** 单文档页数上限 */
    int maxPages();
}

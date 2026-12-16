package com.free.page.service;

import com.free.common.core.PageResult;
import com.free.page.model.dto.MaterialListDTO;
import com.free.page.model.dto.MaterialUpdateDTO;
import com.free.page.model.vo.MaterialConfigVO;
import com.free.page.model.vo.MaterialVO;

public interface MaterialService {

    PageResult<MaterialVO> list(MaterialListDTO dto);

    MaterialVO detail(Long id);

    /** 上传并保存一个物料（二进制已有调用方读取好，便于单测）。 */
    MaterialVO upload(byte[] content, String originalFilename, String contentTypeHint,
                      String name, String type, Long uploaderId, String uploaderName);

    MaterialVO update(MaterialUpdateDTO dto, Long userId, String username);

    /** 软删除：从物料库列表隐藏，但已生成的资源 URL 仍可访问，避免已发布页面裂图。 */
    void delete(Long id, Long userId, String username);

    /** 按对外 assetKey 读取二进制（包含已软删的物料）。 */
    MaterialAsset loadAsset(String assetKey);

    MaterialConfigVO config();

    record MaterialAsset(byte[] content, String contentType, String filename, String type) {
    }
}

package com.free.page.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.free.page.model.entity.PgMaterial;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PgMaterialMapper extends BaseMapper<PgMaterial> {

    /**
     * 按对外 assetKey 读取（包含已软删的行）。
     * <p>
     * 物料软删只是从物料库列表里隐藏，已有 PageSchema 里的 URL 仍应能渲染；
     * 因此这里用原生 SQL 绕开 @TableLogic 的 deleted=0 过滤。若将来要真正回收文件，
     * 需要先做页面引用检查，再物理删除 GridFS 文件。
     */
    @Select("SELECT id, name, type, filename, content_type, size, width, height, sha256, "
            + "grid_fs_id, asset_key, uploader_id, uploader_name, deleted, created_at, updated_at "
            + "FROM pg_material WHERE asset_key = #{assetKey} LIMIT 1")
    PgMaterial selectByAssetKeyIncludingDeleted(@Param("assetKey") String assetKey);
}

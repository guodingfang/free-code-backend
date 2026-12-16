package com.free.page.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.free.page.model.entity.PgMaterial;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface PgMaterialMapper extends BaseMapper<PgMaterial> {

    /**
     * 按对外 assetKey 读取（包含已软删的行）。
     * <p>
     * 物料软删只是从物料库列表里隐藏，已有 PageSchema 里的 URL 仍应能渲染；
     * 因此这里用原生 SQL 绕开 @TableLogic 的 deleted=0 过滤。若将来要真正回收文件，
     * 需要先做页面引用检查，再物理删除 GridFS 文件。
     * <p>
     * 只取读取资源需要的列（不查 tags，避免该字段的 JSON typeHandler 依赖）；
     * 其余列按 map-underscore-to-camel-case 自动映射。
     */
    @Select("SELECT id, name, type, filename, content_type, size, width, height, sha256, "
            + "grid_fs_id, asset_key, uploader_id, uploader_name, deleted, created_at, updated_at "
            + "FROM pg_material WHERE asset_key = #{assetKey} LIMIT 1")
    PgMaterial selectByAssetKeyIncludingDeleted(@Param("assetKey") String assetKey);

    /** 历史物料（space_id=0）回填到默认空间。 */
    @Update("UPDATE pg_material SET space_id = #{spaceId} WHERE space_id = 0 OR space_id IS NULL")
    int backfillSpaceId(@Param("spaceId") Long spaceId);

    /** 各空间下的有效物料数量（软删排除）。 */
    @Select("SELECT space_id, COUNT(*) AS material_count FROM pg_material WHERE deleted = 0 GROUP BY space_id")
    @Results({
            @Result(column = "space_id", property = "spaceId"),
            @Result(column = "material_count", property = "materialCount")
    })
    List<SpaceCount> countBySpace();

    class SpaceCount {
        private Long spaceId;
        private Long materialCount;

        public Long getSpaceId() {
            return spaceId;
        }

        public void setSpaceId(Long spaceId) {
            this.spaceId = spaceId;
        }

        public Long getMaterialCount() {
            return materialCount;
        }

        public void setMaterialCount(Long materialCount) {
            this.materialCount = materialCount;
        }
    }
}

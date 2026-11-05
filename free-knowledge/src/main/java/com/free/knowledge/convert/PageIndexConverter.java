package com.free.knowledge.convert;

import com.free.knowledge.model.entity.RqPageIndex;
import com.free.knowledge.model.vo.PageIndexVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Mappings;
import org.mapstruct.ReportingPolicy;

/**
 * 页面逻辑索引实体到 VO 的投影；列表与计数保持为空集合 / 0，避免前端判空。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface PageIndexConverter {

    @Mappings({
            @Mapping(target = "elementTypes",
                    expression = "java(index.getElementTypes() == null ? java.util.List.of() : index.getElementTypes())"),
            @Mapping(target = "apiCodes",
                    expression = "java(index.getApiCodes() == null ? java.util.List.of() : index.getApiCodes())"),
            @Mapping(target = "dictTypes",
                    expression = "java(index.getDictTypes() == null ? java.util.List.of() : index.getDictTypes())"),
            @Mapping(target = "variableCodes",
                    expression = "java(index.getVariableCodes() == null ? java.util.List.of() : index.getVariableCodes())"),
            @Mapping(target = "dataSourceCodes",
                    expression = "java(index.getDataSourceCodes() == null ? java.util.List.of() : index.getDataSourceCodes())"),
            @Mapping(target = "componentCount",
                    expression = "java(index.getComponentCount() == null ? 0 : index.getComponentCount())")
    })
    PageIndexVO toVO(RqPageIndex index);
}

package com.free.knowledge.convert;

import com.free.knowledge.model.entity.RqJob;
import com.free.knowledge.model.vo.JobVO;
import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;

/** 知识任务记录实体到 VO 的投影。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface JobConverter {

    JobVO toVO(RqJob job);
}

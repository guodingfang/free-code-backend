package com.free.system.convert;

import com.free.system.model.entity.SysLog;
import com.free.system.model.vo.LogVO;
import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;

/** 审计日志实体到 VO 的投影。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface LogConverter {

    LogVO toVO(SysLog log);
}

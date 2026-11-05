package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "统一关联查询结果")
public class LinkListResultVO {

    private List<LinkItemVO> list;
}

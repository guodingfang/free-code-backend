package com.free.knowledge.service;

import com.free.knowledge.model.dto.MetricValuesDTO;
import com.free.knowledge.model.vo.MetricValueHealthVO;
import com.free.knowledge.model.vo.MetricValueVO;

import java.util.List;

public interface MetricValueService {

    List<MetricValueVO> values(MetricValuesDTO dto);

    MetricValueHealthVO health();
}

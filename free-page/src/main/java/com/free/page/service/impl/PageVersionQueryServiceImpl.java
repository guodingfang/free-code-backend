package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.page.mapper.PgPageEnvMapper;
import com.free.page.mapper.PgPageVersionMapper;
import com.free.page.model.entity.PgPageEnv;
import com.free.page.model.entity.PgPageVersion;
import com.free.page.model.vo.PageVersionVO;
import com.free.page.service.PageVersionQueryService;
import com.free.page.util.PageEnvSupport;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 页面版本列表与环境指针投影。
 */
@Service
@RequiredArgsConstructor
public class PageVersionQueryServiceImpl implements PageVersionQueryService {

    private final PgPageVersionMapper pageVersionMapper;
    private final PgPageEnvMapper pageEnvMapper;
    private final com.free.page.convert.PageConverter pageConverter;

    @Override
    public List<PageVersionVO> versions(Long pageId) {
        List<PgPageVersion> versions = pageVersionMapper.selectList(
                new LambdaQueryWrapper<PgPageVersion>()
                        .eq(PgPageVersion::getPageId, pageId)
                        // 语义化版本号的字符串序不等于版本序（1.10.0 会排在 1.9.0 前面）；
                        // 版本列表按 createdAt 倒序返回，取最新/回滚选择都走时间。
                        .orderByDesc(PgPageVersion::getCreatedAt)
                        .orderByDesc(PgPageVersion::getId)
        );

        // 版本与环境是多对一：一次查完当前部署指针，避免逐版本查询
        Map<String, List<String>> envsByVersion = pageEnvMapper.selectList(
                        new LambdaQueryWrapper<PgPageEnv>().eq(PgPageEnv::getPageId, pageId))
                .stream()
                .collect(Collectors.groupingBy(PgPageEnv::getVersion,
                        Collectors.mapping(PgPageEnv::getEnv, Collectors.toList())));

        return versions.stream().map(version -> {
            PageVersionVO vo = pageConverter.toVersionVO(version);
            vo.setEnvs(orderEnvs(envsByVersion.get(version.getVersion())));
            return vo;
        }).collect(Collectors.toList());
    }

    /**
     * 环境展示顺序固定为 test、pre、prod；未知值忽略（dev 读工作副本，不参与部署）。
     */
    private List<String> orderEnvs(List<String> envs) {
        List<String> ordered = new ArrayList<>();
        if (envs == null) {
            return ordered;
        }
        if (envs.contains(PageEnvSupport.ENV_TEST)) {
            ordered.add(PageEnvSupport.ENV_TEST);
        }
        if (envs.contains(PageEnvSupport.ENV_PRE)) {
            ordered.add(PageEnvSupport.ENV_PRE);
        }
        if (envs.contains(PageEnvSupport.ENV_PROD)) {
            ordered.add(PageEnvSupport.ENV_PROD);
        }
        return ordered;
    }
}

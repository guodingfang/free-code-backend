package com.free.page.config;

import com.free.page.service.MaterialSpaceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时确保默认物料空间存在，并把历史 space_id=0 的物料回填进去。
 * <p>
 * 失败不阻塞启动（例如数据库尚未执行 V28 迁移），只在日志里提示；
 * 后续上传物料时仍会再次尝试初始化默认空间。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MaterialSpaceBootstrapRunner implements ApplicationRunner {

    private final MaterialSpaceService materialSpaceService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            materialSpaceService.ensureDefaultSpace();
        } catch (Exception e) {
            log.warn("物料默认空间初始化失败（请确认 sql/V28__material_space_tag.sql 已执行）: {}",
                    e.getMessage());
        }
    }
}

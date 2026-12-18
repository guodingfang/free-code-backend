package com.free.page.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.model.entity.PgModule;
import com.free.page.util.PagePathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 启动时回填模块 slug。
 * <p>
 * 存量模块的 {@code slug} 为 NULL，而 URL 段必须由后端权威生成（不能在前端做
 * kebab ↔ 驼峰转换，否则两处规则会漂移）。放在这里而不是 SQL 里，是因为 kebab 规则
 * 必须与运行期 {@link PagePathSupport#slugFromCode(String)} 逐字一致。
 * <p>
 * 幂等：只处理 {@code slug IS NULL} 的行；生成结果与已有 slug 冲突时跳过并告警
 * （此时由管理员显式指定 slug），绝不因为一条数据让整个服务起不来。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ModuleSlugBackfillRunner implements ApplicationRunner {

    private final PgModuleMapper moduleMapper;

    @Override
    public void run(ApplicationArguments args) {
        try {
            backfill();
        } catch (Exception e) {
            // 回填失败不影响启动：读取路径仍会走 ModuleServiceImpl 的懒回填兜底
            log.warn("模块 slug 回填失败，已跳过: {}", e.getMessage());
        }
    }

    private void backfill() {
        List<PgModule> missing = moduleMapper.selectList(
                new LambdaQueryWrapper<PgModule>().isNull(PgModule::getSlug));
        if (missing.isEmpty()) {
            return;
        }
        Set<String> taken = new HashSet<>();
        moduleMapper.selectList(new LambdaQueryWrapper<PgModule>().isNotNull(PgModule::getSlug))
                .forEach(module -> taken.add(module.getSlug()));

        int filled = 0;
        for (PgModule module : missing) {
            String slug = PagePathSupport.slugFromCode(module.getCode());
            if (slug == null) {
                log.warn("模块 code 无法生成 slug，跳过: id={}, code={}", module.getId(), module.getCode());
                continue;
            }
            if (!taken.add(slug)) {
                log.warn("模块 slug 冲突已跳过: id={}, code={}, slug={}", module.getId(), module.getCode(), slug);
                continue;
            }
            try {
                PgModule patch = new PgModule();
                patch.setId(module.getId());
                patch.setSlug(slug);
                moduleMapper.updateById(patch);
                filled++;
            } catch (Exception e) {
                taken.remove(slug);
                log.warn("模块 slug 回填失败: id={}, slug={}, err={}", module.getId(), slug, e.getMessage());
            }
        }
        if (filled > 0) {
            log.info("模块 slug 回填完成: {} 条", filled);
        }
    }
}

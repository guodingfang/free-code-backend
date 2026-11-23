package com.free.page.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.stereotype.Component;

/**
 * Mongo 写入容错：允许 Map 键里出现点号。
 * <p>
 * 背景（线上会直接 5000）：{@code config.props} 里可能出现 {@code "formWrap.multiple"} 这类
 * **带点号的扁平键**。Spring Data 默认直接拒绝：
 * <pre>
 * MappingException: Map key formItem.label contains dots but no replacement was configured
 * </pre>
 * 实测一条营收分析页的 schema 里有 88 个这种键，于是「保存页面」必然失败。
 * schema 既来自模型、也可能被用户从外部粘贴进来，服务端不该因此崩。
 * <p>
 * 处理方式：写入时把 {@code .} 换成 {@link #DOT_REPLACEMENT}，读取时换回 ——
 * 对应用透明，且不改动用户看到的键名。
 * 替换字符选 U+FF0E（全角句点），中文 schema 里几乎不可能自然出现。
 * <p>
 * 为什么用 {@link BeanPostProcessor} 而不是自定义 {@code MongoTemplate} Bean：
 * Boot 3.2 没有暴露 converter 定制扩展点，而自己 new 一个 template 会丢掉
 * 自动配置里的连接池、序列化、审计等设置。这里只「补一刀」，其余保持 Boot 装配结果。
 */
@Slf4j
@Component
public class MapKeyDotTolerantProcessor implements BeanPostProcessor {

    /** 全角句点，仅用于 Mongo 存储层的键名转义 */
    private static final String DOT_REPLACEMENT = "\uFF0E";

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof MongoTemplate template
                && template.getConverter() instanceof MappingMongoConverter converter) {
            try {
                converter.setMapKeyDotReplacement(DOT_REPLACEMENT);
                // 不重新初始化的话，初始化时缓存的「未配置替换」状态仍然生效
                converter.afterPropertiesSet();
                log.info("Mongo 已允许 Map 键含点号（存储层转义为 U+FF0E，读写自动还原）");
            } catch (Exception e) {
                // 配置失败不能让服务起不来：退化成旧行为（含点号键写入报错），但服务可用
                log.warn("Mongo 点号键转义配置失败，含点号 Map 键将无法写入: {}", e.getMessage());
            }
        }
        return bean;
    }
}

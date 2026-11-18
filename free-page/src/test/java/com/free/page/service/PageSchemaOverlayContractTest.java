package com.free.page.service;

import com.free.page.model.document.PageSchemaDoc;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 页面 Schema 顶层扩展字段（{@code overlays} / {@code styleSetIds}）的契约约束。
 * <p>
 * 这两个字段曾经不在 {@link PageSchemaDoc} 里，保存时被静默丢弃：接口返回成功、用户看到
 * 「已保存」，刷新后弹框层全部消失。这里锁住三件事：
 * <ol>
 *   <li>实体上确实有这两个字段（否则 Mongo 不会存）；</li>
 *   <li>深拷贝不共享引用（否则改工作副本会连带改掉已发布环境）；</li>
 *   <li>{@code null} 与 {@code []} 语义不同，不能被归一成同一个值。</li>
 * </ol>
 */
class PageSchemaOverlayContractTest {

    @Test
    void schemaDocCarriesOverlayAndStyleSetFields() throws Exception {
        assertThat(PageSchemaDoc.class.getDeclaredField("overlays")).isNotNull();
        assertThat(PageSchemaDoc.class.getDeclaredField("styleSetIds")).isNotNull();
    }

    @Test
    void deepCopyDoesNotShareNestedReferences() throws Exception {
        Map<String, Object> overlay = new LinkedHashMap<>();
        overlay.put("id", "overlay_1");
        overlay.put("kind", "modal");
        List<Map<String, Object>> nestedElements = new ArrayList<>();
        Map<String, Object> child = new LinkedHashMap<>();
        child.put("id", "form_1");
        nestedElements.add(child);
        overlay.put("elements", nestedElements);

        List<Object> source = new ArrayList<>();
        source.add(overlay);

        Object copied = invokeDeepCopy(source);

        assertThat(copied).isEqualTo(source);
        // 改原对象不能影响副本
        nestedElements.add(new LinkedHashMap<>(Map.of("id", "form_2")));
        assertThat(toString(copied)).doesNotContain("form_2");
    }

    @Test
    void styleSetIdNormalizationKeepsNullAndEmptyDistinct() throws Exception {
        // null = 跟随模块；[] = 显式不使用。二者语义不同，不能合并。
        assertThat(invokeNormalize(null)).isNull();
        assertThat(invokeNormalize(new ArrayList<>())).isNotNull().isEmpty();
        assertThat(invokeNormalize(List.of("12", 13))).containsExactly("12", "13");
        // 非列表的脏数据按「跟随模块」处理，不抛异常
        assertThat(invokeNormalize("12,13")).isNull();
    }

    private static Object invokeDeepCopy(Object source) throws Exception {
        Object service = newService();
        Method method = service.getClass().getDeclaredMethod("deepCopy", Object.class);
        method.setAccessible(true);
        return method.invoke(service, source);
    }

    private static List<String> invokeNormalize(Object raw) throws Exception {
        Object service = newService();
        Method method = service.getClass().getDeclaredMethod("normalizeStyleSetIds", Object.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<String> result = (List<String>) method.invoke(service, raw);
        return result;
    }

    /**
     * 只验证私有方法的行为，不需要完整装配：用无参构造 + null 字段即可，
     * 这两个方法都不碰任何依赖。
     */
    private static Object newService() throws Exception {
        var ctor = Class.forName("com.free.page.service.impl.PageServiceImpl")
                .getDeclaredConstructors()[0];
        Object[] args = new Object[ctor.getParameterCount()];
        ctor.setAccessible(true);
        return ctor.newInstance(args);
    }

    private static String toString(Object value) {
        return String.valueOf(value);
    }
}

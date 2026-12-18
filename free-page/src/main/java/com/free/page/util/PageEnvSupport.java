package com.free.page.util;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 页面环境相关的取值工具。
 * <p>
 * 公开读接口（{@code GET /api/pages/published}）按 {@code env} 把模块里「按环境配置」的字段
 * 解析成当前环境的值，其它环境一律不返回：
 * <ul>
 *   <li>{@code dev}：始终读取工作副本（未发布也可读），不使用部署指针；</li>
 *   <li>{@code test} / {@code pre} / {@code prod}：读取对应环境的部署快照；</li>
 *   <li>{@code module.envs}：只返回 {@code envs[env]} 这一个配置对象，缺失时返回 {@code {}}；</li>
 *   <li>{@code interceptors}：条目里的 {@code valueByEnv[env]} 覆盖 {@code value}，
 *       解析后删除 {@code valueByEnv}，没有该环境的覆盖就保留原 {@code value}（兜底）。</li>
 * </ul>
 * 拦截器条目（包括 token 等敏感请求头）**原样保留**，不做丢弃。
 * 注意：这意味着如果某环境兜底到真实字面量凭据，公开接口会把它下发给匿名调用方。
 */
public final class PageEnvSupport {

    /** 开发环境：读取工作副本，不参与发布/部署。 */
    public static final String ENV_DEV = "dev";
    public static final String ENV_TEST = "test";
    public static final String ENV_PRE = "pre";
    public static final String ENV_PROD = "prod";

    private PageEnvSupport() {
    }

    /**
     * 环境参数归一化：缺省 prod；只接受 dev / test / pre / prod。
     */
    public static String normalize(String env) {
        if (!StringUtils.hasText(env)) {
            return ENV_PROD;
        }
        String value = env.trim().toLowerCase();
        if (!ENV_DEV.equals(value) && !ENV_TEST.equals(value)
                && !ENV_PRE.equals(value) && !ENV_PROD.equals(value)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "env 只能是 dev / test / pre / prod");
        }
        return value;
    }

    /**
     * 写操作（发布 / 部署 / 下线）只接受真实环境；dev 永远读工作副本，不需要指针。
     */
    public static String requireDeployable(String env) {
        String value = normalize(env);
        if (ENV_DEV.equals(value)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "dev 环境始终读取工作副本，无需发布 / 部署 / 下线");
        }
        return value;
    }

    /**
     * 是否为开发环境。{@code dev} 读工作副本（未发布 / 已下线也可读），
     * 且公开接口对它**不做敏感键脱敏**——本地联调需要拿到真实 token。
     * <p>
     * 入参必须是 {@link #normalize(String)} 之后的环境名。
     */
    public static boolean isDev(String env) {
        return ENV_DEV.equals(env);
    }

    /**
     * 取出当前环境的配置对象；没有该环境的配置时返回空 Map。
     * <p>
     * 严格按 env 匹配（不做 prd → prod 之类的别名映射），避免把别的环境配置误当成生产配置。
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> resolveEnvConfig(Map<String, Object> envs, String env) {
        if (envs == null) {
            return new LinkedHashMap<>();
        }
        Object value = envs.get(env);
        if (value instanceof Map<?, ?> map) {
            return copyMap((Map<String, Object>) map);
        }
        return new LinkedHashMap<>();
    }

    /**
     * 解析拦截器结构里的 {@code valueByEnv}：
     * 当前环境有覆盖值时用它覆盖 {@code value}，随后删除 {@code valueByEnv}。
     */
    public static Object resolveInterceptors(Object node, String env) {
        return resolveNode(node, env);
    }

    private static Object resolveNode(Object node, String env) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                // 覆盖表本身不下发，只下发解析后的 value
                if ("valueByEnv".equals(key)) {
                    continue;
                }
                copy.put(key, resolveNode(entry.getValue(), env));
            }
            Object byEnv = map.get("valueByEnv");
            if (byEnv instanceof Map<?, ?> overrides && overrides.get(env) != null) {
                copy.put("value", copyNode(overrides.get(env)));
            }
            return copy;
        }
        if (node instanceof Collection<?> collection) {
            List<Object> list = new ArrayList<>(collection.size());
            collection.forEach(item -> list.add(resolveNode(item, env)));
            return list;
        }
        if (node instanceof Object[] array) {
            List<Object> list = new ArrayList<>(array.length);
            for (Object item : array) {
                list.add(resolveNode(item, env));
            }
            return list;
        }
        return node;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copyMap(Map<String, Object> map) {
        Map<String, Object> copy = new LinkedHashMap<>(map.size());
        map.forEach((key, value) -> copy.put(key, copyNode(value)));
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static Object copyNode(Object node) {
        if (node instanceof Map<?, ?> map) {
            return copyMap((Map<String, Object>) map);
        }
        if (node instanceof Collection<?> collection) {
            List<Object> list = new ArrayList<>(collection.size());
            collection.forEach(item -> list.add(copyNode(item)));
            return list;
        }
        return node;
    }
}

package com.free.common.security;

/**
 * 用户上下文工具类
 * 从 Gateway 注入的请求头中读取用户信息
 */
public class UserContext {

    private static final ThreadLocal<Long> userId = new ThreadLocal<>();
    private static final ThreadLocal<String> username = new ThreadLocal<>();
    private static final ThreadLocal<String> jti = new ThreadLocal<>();

    public static void set(Long uid, String uname) {
        userId.set(uid);
        username.set(uname);
    }

    public static void set(Long uid, String uname, String tokenJti) {
        userId.set(uid);
        username.set(uname);
        jti.set(tokenJti);
    }

    public static Long getUserId() {
        return userId.get();
    }

    public static String getUsername() {
        return username.get();
    }

    public static String getJti() {
        return jti.get();
    }

    public static void clear() {
        userId.remove();
        username.remove();
        jti.remove();
    }
}

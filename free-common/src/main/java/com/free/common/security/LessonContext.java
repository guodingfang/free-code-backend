package com.free.common.security;

/**
 * 规则注入开关：标识「这次请求要不要带上学到的规则」。
 * <p>
 * <b>为什么需要它</b>：规则会被拼进每一次生成的 prompt。上线之后一旦发现
 * 某条规则让生成变差，必须能立刻把"整层"关掉回到基线，而不是逐条去退役
 * —— 后者要改 N 次、还可能漏掉一条。
 * <p>
 * <b>为什么用请求头而不是塞进 context</b>：{@code BasePageScene} 会把整个 context
 * 序列化进 prompt。把开关标记塞进去会直接改变生成行为，于是"对照组"就不再是
 * 原来的链路了 —— 评测的意义随之消失。{@code EvalContext} 当初踩过同一个坑，
 * 这里沿用它验证过的做法。
 * <p>
 * 与 {@link EvalContext} 同构（ThreadLocal + 拦截器清理），生命周期完全一致。
 */
public class LessonContext {

    /** 请求头：{@code auto}（默认，注入）/ {@code off}（关闭注入） */
    public static final String HEADER_LESSONS = "X-Lessons";

    public static final String MODE_AUTO = "auto";
    public static final String MODE_OFF = "off";

    private static final ThreadLocal<String> mode = new ThreadLocal<>();

    private LessonContext() {
    }

    public static void set(String value) {
        if (value == null || value.isBlank()) {
            mode.remove();
            return;
        }
        String normalized = value.trim().toLowerCase();
        if (MODE_OFF.equals(normalized)) {
            mode.set(MODE_OFF);
        } else {
            // 除了显式的 off，其它值一律按 auto 处理：
            // 一个打错的值不该让整个注入静默消失。
            mode.set(MODE_AUTO);
        }
    }

    /** 是否允许注入；未设置头时为 {@code true} */
    public static boolean enabled() {
        return !MODE_OFF.equals(mode.get());
    }

    /** 当前模式；未设置返回 {@code auto} */
    public static String mode() {
        String current = mode.get();
        return current == null ? MODE_AUTO : current;
    }

    public static void clear() {
        mode.remove();
    }
}

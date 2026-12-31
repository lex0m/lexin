package io.github.lex0m.lexin;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 安装去重（v1.7.24，配合 {@link Hot} 的热生效）。
 *
 * 两件事必须同时成立：
 *   · 同一个挂点在**同一代类加载器**上只能装一次 —— 重复 hook 同一个方法会让回调跑两遍
 *     （界面会抖、日志会翻倍、某些流程会被执行两次）。
 *   · 换了 loader（微信用 Tinker 热修，真正执行的类是补丁 dex 里那份）之后**必须**重装 ——
 *     否则 hook 挂在没人调用的旧类上，表现就是"面板全绿、功能全哑"。
 *
 * 所以"装没装过"不是布尔值，而是「装在哪一代上」。{@link Features#epoch()} 每次换 loader +1。
 * 失败不记账：装失败（锚点没解析到）之后还允许重试。
 */
final class Once {

    private static final Map<String, Integer> OK = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> FOREVER = new ConcurrentHashMap<>();

    /** 这一代已经成功装过。 */
    static boolean done(String key, int epoch) {
        Integer e = OK.get(key);
        return e != null && e == epoch;
    }

    /** 标记这一代装好了。 */
    static void mark(String key, int epoch) {
        OK.put(key, epoch);
    }

    /** 与类加载器无关的一次性动作（注册生命周期回调、起线程…）。 */
    static boolean claimForever(String key) {
        return FOREVER.putIfAbsent(key, Boolean.TRUE) == null;
    }

    static boolean forever(String key) {
        return FOREVER.containsKey(key);
    }

    private Once() {}
}

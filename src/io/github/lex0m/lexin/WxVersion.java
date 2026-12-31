package io.github.lex0m.lexin;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 宿主版本元数据。临时查询失败不封口；不可见、未就绪时允许后续重试。 */
final class WxVersion {
    /**
     * 三段为主，允许可选的第四段（v1.7.27）。
     *
     * 微信偶尔出现 `8.0.80.1` 这类四段内部版本号；以前整串被判为"未知"，
     * 于是 tableName 为空、锚点回退链整体退化成 DexKit 现找。
     * 现在第四段只做后缀忽略，前三段仍然定位到 `8.0.80` 那张表。
     */
    private static final Pattern VERSION =
            Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+)(?:\\.\\d+)?(?:$|[^0-9.].*)");
    private static volatile Info current = new Info("", 0L);

    private static final class Info {
        final String name;
        final long code;
        final int[] parts;
        Info(String name, long code) { this.name = name; this.code = code; this.parts = parse(name); }
    }

    static synchronized void init(Context ctx) {
        if (ctx == null || (current.code > 0 && !current.name.isEmpty())) return;
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(Veil.HOST, 0);
            if (pi == null) return;
            String name = pi.versionName == null ? "" : pi.versionName.trim();
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            if (code < 0) code = 0;
            if (!name.isEmpty() || code > 0) current = new Info(name, code);
        } catch (Throwable ignored) {
            // 不把暂时不可见或初始化过早缓存成永久未知。
        }
    }

    /** 标准三段版本及带文字后缀的版本；畸形/溢出输入整体视为未知。 */
    static int[] parse(String value) {
        if (value == null) return new int[]{0, 0, 0};
        Matcher m = VERSION.matcher(value.trim());
        if (!m.matches()) return new int[]{0, 0, 0};
        try {
            return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
        } catch (NumberFormatException ignored) { return new int[]{0, 0, 0}; }
    }

    static String name() { return current.name; }
    /** 锚点索引只使用数字三段名，保留原始名称用于诊断。 */
    static String tableName() {
        Info info = current;
        return info.parts[0] > 0 ? info.parts[0] + "." + info.parts[1] + "." + info.parts[2] : "";
    }

    /** 旧 int 调用方保留接口；超出范围时不截断成另一个版本。 */
    static int code() { return current.code <= Integer.MAX_VALUE ? (int) current.code : 0; }
    static long longCode() { return current.code; }
    static String cacheKey() {
        Info info = current;
        return info.name.isEmpty() || info.code <= 0 ? null : "ax2_" + info.name + "_" + info.code;
    }

    static int major() { return current.parts[0]; }
    static int minor() { return current.parts[1]; }
    static int patch() { return current.parts[2]; }
    static boolean atLeast(int a, int b, int c) {
        int[] p = current.parts;
        if (p[0] == 0) return false;
        if (p[0] != a) return p[0] > a;
        if (p[1] != b) return p[1] > b;
        return p[2] >= c;
    }
    static String label() {
        Info info = current;
        if (info.name.isEmpty()) return "未知版本";
        return info.code > 0 ? info.name + " (" + info.code + ")" : info.name;
    }
    private WxVersion() {}
}

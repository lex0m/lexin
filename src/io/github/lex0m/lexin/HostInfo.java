package io.github.lex0m.lexin;

import android.content.Context;

/** 与 WxVersion 使用同一份原子快照，避免两路缓存产生互相矛盾的版本结论。 */
final class HostInfo {
    static int versionCode(Context ctx) { WxVersion.init(ctx); return WxVersion.code(); }
    static String versionName(Context ctx) { WxVersion.init(ctx); return WxVersion.name(); }
    private HostInfo() {}
}

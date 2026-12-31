package io.github.lex0m.lexin;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 朋友圈保留（评论 + 动态）。
 *
 * 旧做法是「把这些类里所有 A/H 调用一律答否」，太粗暴 —— 那两个方法是朋友圈存储层的
 * SQL 执行口，一律拒绝会连带影响正常的读写。这里改成**看 SQL 文本**：
 * 只有 DELETE 语句且目标表是 Sns 系列表（评论/动态/媒体）时才拒绝，
 * 其它语句原样放行。效果就是「别人删掉的评论和动态，本机留副本」，
 * 而不是「朋友圈炸掉」。
 *
 * 类名每个版本都不一样（8.0.78 是 kh5.z / kh5.b0），所以走锚点表 + 自动扫描，
 * 一个版本里可能同时有多个库对象，全部挂上。
 */
final class SnsGuard {

    private static final String T = "svc-sns: ";

    /** 只拦这些表上的删除：评论、动态正文、动态媒体、扩展信息。 */
    private static final String[] PROTECTED = {
            "SNSCOMMENT", "SNSINFO", "SNSMEDIA", "SNSEXT",
    };

    /** 整库级联/建表语句放过：朋友圈下拉刷新会用到，拦了反而出问题。 */
    private static final String[] ALLOW = {
            "DROP TABLE", "CREATE TABLE", "TRUNCATE",
    };

    static void install() {
        if (Once.done("sns", Features.epoch())) return;
        int n = 0;
        n += hook(Anchors.SNS_DB, 2);
        n += hook(Anchors.SNS_DB2, 3);
        // v1.7.24 兜底：锚点缺失的版本（如 8.0.72 的 sns_db/sns_db2 在表里就没有）以前直接判"未适配"，
        // 功能等于没有。这里退到**框架 SQLite 层**：只拦目标表是朋友圈那四张的 DELETE，
        // 判据和锚点路径完全一样（看 SQL 文本），其它语句原样放行。
        int fb = 0;
        if (n == 0) {
            fb = sqliteFallback();
            if (fb > 0) Once.mark("sns", Features.epoch());
        }
        int armed = n + fb;
        Status.armed("朋友圈保留", armed);
        Status.note("朋友圈保留", n > 0
                ? "只拦朋友圈表上的 DELETE，其它 SQL 原样放行"
                : (fb > 0 ? "兜底模式：在框架 SQLite 层拦朋友圈 DELETE（锚点缺失的版本）"
                : "当前微信版本未适配"));
        Log.d(T + "armed=" + n + " fallback=" + fb);
    }

    /**
     * 框架层兜底（v1.7.24）。
     *
     * 挂 {@code SQLiteDatabase#execSQL(String...)} 与 {@code delete(String, String, String[])}，
     * 用**同一套 SQL 文本判据**（{@link #isProtectedDelete}）决定放不放行。
     *
     * 为什么只在锚点缺失时才挂：这是框架热方法，挂上去本身多一分检测面；
     * 锚点可用时用微信自己的 SQL 执行口，更隐蔽也更准。
     */
    private static int sqliteFallback() {
        int n = 0;
        String[] owners = {"com.tencent.wcdb.database.SQLiteDatabase",
                "android.database.sqlite.SQLiteDatabase"};
        for (String owner : owners) {
            Class<?> db;
            try {
                db = Loaders.load(owner);
            } catch (Throwable t) {
                continue;
            }
            if (db == null) continue;
            for (final Method m : db.getDeclaredMethods()) {
                String name = m.getName();
                Class<?>[] pt = m.getParameterTypes();
                try {
                    if ("execSQL".equals(name) && pt.length >= 1 && pt[0] == String.class) {
                        m.setAccessible(true);
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam p) {
                                try {
                                    if (!Prefs.onDefault(Prefs.K_MOMENTS)) return;
                                    if (p.args == null || p.args.length == 0) return;
                                    if (!isProtectedDelete(p.args[0])) return;
                                    Status.hit("朋友圈保留");
                                    p.setResult(null);          // SQL 不执行 ⇒ 删除没发生
                                    Log.d(T + "blocked execSQL delete (fallback)");
                                } catch (Throwable ignored) {
                                    // 有疑问就放行
                                }
                            }
                        });
                        n++;
                    } else if ("delete".equals(name) && pt.length == 3 && pt[0] == String.class) {
                        m.setAccessible(true);
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam p) {
                                try {
                                    if (!Prefs.onDefault(Prefs.K_MOMENTS)) return;
                                    if (p.args == null || p.args.length == 0) return;
                                    Object table = p.args[0];
                                    if (!(table instanceof String)) return;
                                    if (!isProtectedTable((String) table)) return;
                                    Status.hit("朋友圈保留");
                                    p.setResult(Integer.valueOf(0));   // 0 行被删
                                    Log.d(T + "blocked delete(" + table + ") (fallback)");
                                } catch (Throwable ignored) {
                                    // 同上
                                }
                            }
                        });
                        n++;
                    }
                } catch (Throwable ignored) {
                    // 下一个重载
                }
            }
        }
        Log.d(T + "sqlite fallback armed=" + n);
        return n;
    }

    /** 表名判据（delete() 走的是表名，不是 SQL 文本）。 */
    private static boolean isProtectedTable(String table) {
        if (table == null) return false;
        String t = table.trim().toUpperCase(Locale.ROOT);
        for (String p : PROTECTED) if (t.contains(p)) return true;
        return false;
    }

    /**
     * 挂上槽位里所有类的 SQL 执行口；SQL 不匹配就放行。
     *
     * v1.7.31：方法名按版本变（8.0.80 是 A/H，8.0.81 变成 B/I），不再写死方法名，
     * 改按「参数形状 + boolean 返回」认；槽位类本身由锚点表/自动扫描确定。
     */
    private static int hook(String slot, int params) {
        List<Class<?>> list = Anchors.all(slot);
        int hits = 0;
        for (final Class<?> c : list) {
            for (final Method m : c.getDeclaredMethods()) {
                if (m.getReturnType() != boolean.class) continue;
                if (m.getParameterCount() != params) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt[0] != String.class || pt[1] != String.class) continue;
                if (params == 3 && pt[2] != Object[].class) continue;
                try {
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                if (!Prefs.onDefault(Prefs.K_MOMENTS)) return;
                                if (!isProtectedDelete(p.args[0])) return;
                                Status.hit("朋友圈保留");        // SQL 执行口真的被走到了
                                p.setResult(Boolean.FALSE);      // 「没删掉」，本地副本留下
                                Log.d(T + "blocked delete on " + c.getSimpleName());
                            } catch (Throwable ignored) {
                                // 有疑问就放行
                            }
                        }
                    });
                    hits++;
                } catch (Throwable ignored) {
                    // 下一个重载
                }
            }
        }
        return hits;
    }

    /** 判定：DELETE 语句 + 目标是朋友圈的表。 */
    static boolean isProtectedDelete(Object sqlArg) {
        if (!(sqlArg instanceof String)) return false;
        String sql = ((String) sqlArg).trim().toUpperCase(Locale.ROOT);
        if (sql.isEmpty()) return false;
        if (!sql.startsWith("DELETE")) return false;
        for (String a : ALLOW) {
            if (sql.startsWith(a)) return false;
        }
        for (String t : PROTECTED) {
            if (sql.contains(t)) return true;
        }
        return false;
    }

    private SnsGuard() {}
}

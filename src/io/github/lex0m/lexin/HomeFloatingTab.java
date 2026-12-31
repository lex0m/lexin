package io.github.lex0m.lexin;

import android.graphics.Outline;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 主页仿 TG 悬浮底栏（v1.3.1）。
 *
 * 把微信主页底部的原生 TabBar（com.tencent.mm.ui.LauncherUIBottomTabView，类名未混淆）
 * 改成悬浮圆角卡片：圆角 / 阴影 / 左右侧边距 / 底部抬升。
 *
 * 纯本地 UI 改造：只动 View 外观，不替换导航逻辑、不接 Compose、零联网，检测面最小。
 * 思路同 FloatingFooter（聊天输入栏悬浮化），只是目标 View 换成主页底栏。
 *
 * 参数固定为出厂值：圆角 20dp · 侧边距 12dp · 底部间距 6dp · 阴影 6dp。
 */
final class HomeFloatingTab {

    private static final String T = "svc-hftab: ";

    private static final String TAB_CLS = S.WX_P13;

    private static final int SIDE_MARGIN_DP = 20;
    private static final int BOTTOM_GAP_DP = 14;
    private static final int ELEVATION_DP = 12;

    /** 改过的底栏 + 它原来的背景（关掉开关时按原样还回去）。 */
    private static final java.util.Map<View, android.graphics.drawable.Drawable> TOUCHED =
            java.util.Collections.synchronizedMap(
                    new java.util.WeakHashMap<View, android.graphics.drawable.Drawable>());

    static void install() {
        // v1.7.24：同一代加载器上装过就不再重复挂（热生效会反复调用）
        if (Once.done("hftab", Features.epoch())) return;
        // v1.6 懒挂载：确认配置是关的就不挂（拿不到配置时维持旧行为，免得饿死用户开着的功能）
        if (Storage.confident() && !Prefs.onDefault(Prefs.K_HOME_FLOAT_TAB)) {
            Status.armed("主页悬浮底栏", 0);
            Status.note("主页悬浮底栏", "未开启（默认关，打开开关即刻生效）");
            return;
        }

        Class<?> cls = Silent.cls(Features.loader, TAB_CLS);
        boolean ok = cls != null && hook(cls);
        if (ok) Once.mark("hftab", Features.epoch());
        Status.set("主页悬浮底栏", ok);
        Status.note("主页悬浮底栏", ok ? "主页底栏已悬浮卡片化" : "当前微信版本未适配");
        Log.d(T + "install ok=" + ok + " cls=" + (cls == null ? "null" : cls.getName()));
    }

    private static boolean hook(Class<?> cls) {
        int n = 0;
        try {
            // 构造后立即设圆角 + 阴影（不依赖 LayoutParams）
            XposedBridge.hookAllConstructors(cls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!Prefs.onDefault(Prefs.K_HOME_FLOAT_TAB)) return;
                        if (p.thisObject instanceof View) {
                            View v = (View) p.thisObject;
                            if (!TOUCHED.containsKey(v)) TOUCHED.put(v, v.getBackground());
                        }
                        applyDrawingStyle(p.thisObject);
                    } catch (Throwable ignored) {
                        // 仅外观
                    }
                }
            });
            n++;

            // 左右边距 / 底部间距要等 attach（父容器 addView 后 LayoutParams 才非空）
            XposedBridge.hookAllMethods(cls, "onAttachedToWindow", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (Prefs.onDefault(Prefs.K_HOME_FLOAT_TAB)) applyMargins(p.thisObject);
                    } catch (Throwable ignored) {
                        // 仅外观
                    }
                }
            });
            n++;
        } catch (Throwable ignored) {
            // 挂不上就算了
        }
        Log.d(T + "hooked=" + n);
        return n > 0;
    }

    private static void applyDrawingStyle(Object obj) {
        if (!(obj instanceof View)) return;
        final View tab = (View) obj;
        final float density = tab.getResources().getDisplayMetrics().density;
        // 半透明玻璃底：让底栏明显「悬浮」在内容上方，而不是贴边的实心白条
        tab.setBackgroundColor(0xB3FFFFFF);
        tab.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                // getOutline 由框架在渲染线程调用，这里抛出去会把异常漏进微信的绘制流程
                // （模块的其它回调都吞异常，唯独这一段以前没有）。
                try {
                    int w = view.getWidth();
                    int h = view.getHeight();
                    if (w <= 0 || h <= 0) return;      // 首次布局前是 0×0，setRoundRect 会抛
                    // 胶囊（灵动岛）：圆角 = 高度一半，两端完全半圆
                    float r = Math.min(h / 2f, (int) (view.getResources().getDisplayMetrics().density * 28));
                    outline.setRoundRect(0, 0, w, h, r);
                } catch (Throwable ignored) {
                    // 画不出圆角就不画，绝不影响宿主
                }
            }
        });
        tab.setClipToOutline(true);
        tab.setElevation(ELEVATION_DP * density);
    }

    private static void applyMargins(Object obj) {
        if (!(obj instanceof View)) return;
        View tab = (View) obj;
        ViewGroup.LayoutParams lp = tab.getLayoutParams();
        if (!(lp instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
        float density = tab.getResources().getDisplayMetrics().density;
        int side = (int) (SIDE_MARGIN_DP * density);
        int bottom = (int) (BOTTOM_GAP_DP * density);
        mlp.leftMargin = side;
        mlp.rightMargin = side;
        mlp.bottomMargin = bottom;
        tab.requestLayout();
    }

    /** 关掉开关：圆角/阴影/半透明底 全部还原成它原来的样子。 */
    static void restoreAll() {
        java.util.Map<View, android.graphics.drawable.Drawable> copy;
        synchronized (TOUCHED) {
            copy = new java.util.LinkedHashMap<>(TOUCHED);
        }
        for (java.util.Map.Entry<View, android.graphics.drawable.Drawable> e : copy.entrySet()) {
            View v = e.getKey();
            try {
                v.setElevation(0f);
                v.setClipToOutline(false);
                v.setOutlineProvider(null);
                v.setBackground(e.getValue());
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    mlp.leftMargin = 0;
                    mlp.rightMargin = 0;
                    mlp.bottomMargin = 0;
                }
                v.requestLayout();
            } catch (Throwable ignored) {
                // 单个失败不影响其它
            }
        }
        TOUCHED.clear();
    }

    private HomeFloatingTab() {}
}

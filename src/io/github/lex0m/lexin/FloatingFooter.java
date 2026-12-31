package io.github.lex0m.lexin;

import android.graphics.Outline;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 悬浮聊天底栏（v1.3）。
 *
 * 把微信聊天页底部的输入栏（ChatFooter）改成悬浮卡片：圆角、阴影、左右侧边距、底部抬升。
 * 思路照抄 CrackerCat/wcx 的 FloatingChatFooter（hook ChatFooter 构造 + onAttachedToWindow）。
 *
 * 参数固定为出厂值（可在后续版本加面板调节）：
 *   圆角 24dp · 侧边距 12dp · 底部间距 4dp · 阴影 4dp
 *
 * ChatFooter 类名在微信里长期未混淆（pluginsdk 包），但为跨版本稳健仍走锚点 exact 槽位，
 * 拿不到就退回直接 Class.forName。
 */
final class FloatingFooter {

    private static final String T = "svc-ffoot: ";

    private static final String CHAT_FOOTER_CLS = S.WX_P5;

    private static final int SIDE_MARGIN_DP = 20;
    private static final int MAX_CORNER_DP = 36;
    private static final int ELEVATION_DP = 8;

    private static volatile Class<?> footerCls;

    /**
     * 已经被我们改过的底栏（弱引用，不会拖住宿主的 View）。
     * 关掉开关时靠它把当前页还原 —— 否则旧页面的圆角/边距会一直留到下次进聊天。
     */
    private static final java.util.Map<View, Boolean> TOUCHED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<View, Boolean>());

    static void install() {
        // v1.7.24：这一代加载器上已经装好了，直接返回（热生效可以安全地重复调用）
        if (Once.done("ffoot", Features.epoch())) return;
        // v1.6 懒挂载：确认配置是关的就不挂（拿不到配置时维持旧行为，免得饿死用户开着的功能）
        if (Storage.confident() && !Prefs.onDefault(Prefs.K_FLOAT_FOOTER)) {
            Status.armed("悬浮聊天底栏", 0);
            Status.note("悬浮聊天底栏", "未开启（默认关，打开开关即刻生效）");
            return;
        }

        footerCls = Anchors.cls(Anchors.CHAT_FOOTER);
        if (footerCls == null) {
            footerCls = Silent.cls(Features.loader, CHAT_FOOTER_CLS);
        }
        boolean ok = footerCls != null && hook();
        if (ok) Once.mark("ffoot", Features.epoch());
        Status.set("悬浮聊天底栏", ok);
        Status.note("悬浮聊天底栏", ok ? "聊天输入栏已悬浮卡片化" : "当前微信版本未适配");
        Log.d(T + "install ok=" + ok + " cls=" + (footerCls == null ? "null" : footerCls.getName()));
    }

    private static boolean hook() {
        if (footerCls == null) return false;
        int n = 0;
        try {
            // 构造后立即设圆角 + 阴影（不依赖 LayoutParams）
            XposedBridge.hookAllConstructors(footerCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!Prefs.onDefault(Prefs.K_FLOAT_FOOTER)) return;
                        final Object footer = p.thisObject;
                        if (footer instanceof View) TOUCHED.put((View) footer, Boolean.TRUE);
                        applyDrawingStyle(footer);
                        // 边距要等父容器 addView 之后（LayoutParams 才有），用 View.post 等一趟。
                        // 以前挂 onAttachedToWindow，但 8.0.80 的 ChatFooter 没声明这个方法
                        // （继承自 View），hookAllMethods 拿不到 → 白挂一个。
                        if (footer instanceof android.view.View) {
                            ((android.view.View) footer).post(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        applySideMargins(footer);
                                    } catch (Throwable ignored) {
                                        // 仅外观
                                    }
                                }
                            });
                        }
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

    /** 圆角 + 阴影：构造后即可设置，不依赖 LayoutParams。 */
    private static void applyDrawingStyle(Object obj) {
        if (!(obj instanceof View)) return;
        final View footer = (View) obj;
        final float density = footer.getResources().getDisplayMetrics().density;
        footer.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                // 同 HomeFloatingTab：框架在渲染线程调用，异常会漏进微信绘制。
                try {
                    int w = view.getWidth();
                    int h = view.getHeight();
                    if (w <= 0 || h <= 0) return;
                    // 胶囊（灵动岛）：圆角 = 高度一半（输入行收起时是完整胶囊），
                    // 上限 36dp —— 表情面板展开时高度骤增，别圆成椭圆。
                    // 用 view 自身高度作边界（不能加 bottomMargin：微信把它设成 -键盘高，加了会塌成 1px）。
                    float r = Math.min(h / 2f, MAX_CORNER_DP * density);
                    outline.setRoundRect(0, 0, w, h, r);
                } catch (Throwable ignored) {
                    // 画不出圆角就不画
                }
            }
        });
        footer.setClipToOutline(true);
        footer.setElevation(ELEVATION_DP * density);
    }

    /** 左右侧边距：让输入栏呈现悬浮卡片的内缩。 */
    private static void applySideMargins(Object obj) {
        if (!(obj instanceof View)) return;
        View footer = (View) obj;
        ViewGroup.LayoutParams lp = footer.getLayoutParams();
        if (!(lp instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
        int m = (int) (SIDE_MARGIN_DP * footer.getResources().getDisplayMetrics().density);
        mlp.leftMargin = m;
        mlp.rightMargin = m;
        footer.requestLayout();
    }

    /**
     * 关掉开关时把已经改过的底栏还原（{@link Hot} 调用）。
     *
     * 只还原"我们确实动过的"那几个 View：圆角/裁剪/阴影归零，左右边距归零。
     * 没动过的一个都不碰 —— 宁可少还原，也不要在宿主里乱改布局。
     */
    static void restoreAll() {
        java.util.List<View> list;
        synchronized (TOUCHED) {
            list = new java.util.ArrayList<>(TOUCHED.keySet());
        }
        for (View v : list) {
            try {
                v.setElevation(0f);
                v.setClipToOutline(false);
                v.setOutlineProvider(null);
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    mlp.leftMargin = 0;
                    mlp.rightMargin = 0;
                    v.requestLayout();
                }
            } catch (Throwable ignored) {
                // 单个 View 还原失败不影响其它
            }
        }
        TOUCHED.clear();
    }

    private FloatingFooter() {}
}

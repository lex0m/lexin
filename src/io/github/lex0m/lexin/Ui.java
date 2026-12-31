package io.github.lex0m.lexin;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * 界面套件：面板和模块侧两个 Activity 共用。
 *
 * 全部用代码画（没有布局 XML、没有 drawable 资源）—— 面板跑在微信进程里，
 * 只能靠代码构建视图。配色走「浅灰底 + 白卡片 + 冷色主色」，圆角 14dp、留白 16dp，
 * 分组各配一个强调色，开关也按强调色着色。
 */
final class Ui {

    /**
     * 组件被谁拉起的：只认「本模块自己」和「微信」，其余直接拒。
     *
     * 为什么要这个而不是 android:exported="false"：SettingsActivity / ConvertActivity 是
     * 微信进程拉起的（跨 uid），关掉导出功能就断；所以保留导出、在入口卡 uid。
     * 拿不到 launchedFromUid 时（同进程启动/系统拉起）放行，避免把正常路径锁死。
     */
    static boolean launchedByTrusted(android.app.Activity a) {
        try {
            if (a == null) return false;
            int uid = a.getLaunchedFromUid();
            if (uid < 0) return true;
            if (uid == android.os.Process.myUid()) return true;
        int host = a.getPackageManager().getPackageUid(Veil.HOST, 0);
            return uid == host;
        } catch (Throwable t) {
            return true;
        }
    }


    // ── 配色 ────────────────────────────────────────────────────────────────

    /**
     * 基础配色（v1.7.27 起改成**可切换**）。
     *
     * 以前是 static final：系统深色模式下只能靠 {@link #noForceDark} 禁止系统强转，
     * 面板永远是浅色 —— 夜里看是一块发光板，也是用户反馈里"深色系统下面板还是白的"。
     * 现在由 {@link #theme(Context)} 按当前 uiMode 切成深/浅两套，
     * 所有调用点（面板、独立设置页、各种对话框）共用同一组字段，改一处即可。
     */
    static int BG = 0xFFF3F4F7;
    static int CARD = 0xFFFFFFFF;
    static int TITLE = 0xFF15171C;
    static int TEXT = 0xFF2A2E36;
    static int SUB = 0xFF8A8F9A;
    static int LINE = 0xFFEDEFF3;
    /** 当前是否深色（切换后由 card()/pageBg() 决定玻璃底色）。 */
    private static volatile boolean dark = false;

    /**
     * 按系统深浅色切配色。幂等、无副作用，面板/活动每次创建时调一次。
     *
     * 不用 {@link Env#night()}：Env 只在微信进程 init 过，模块自己的 Activity 里
     * 可能还没探测；这里直接读 Configuration，任何进程都成立。
     */
    static void theme(Context ctx) {
        boolean night = false;
        try {
            int mode = ctx.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            night = mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable ignored) {
            night = false;
        }
        dark = night;
        if (night) {
            BG = 0xFF0E1116;
            CARD = 0xFF1A1E25;
            TITLE = 0xFFF3F5F9;
            TEXT = 0xFFD9DEE7;
            SUB = 0xFF98A0AC;
            LINE = 0xFF2A303A;
        } else {
            BG = 0xFFF3F4F7;
            CARD = 0xFFFFFFFF;
            TITLE = 0xFF15171C;
            TEXT = 0xFF2A2E36;
            SUB = 0xFF8A8F9A;
            LINE = 0xFFEDEFF3;
        }
    }

    static boolean dark() {
        return dark;
    }
    static final int ACCENT = 0xFF4A6CF7;
    static final int ACCENT_DEEP = 0xFF7C5CFC;
    static final int OK = 0xFF0F9D58;
    static final int WARN = 0xFFE5484D;
    /**
     * 「已就位 · 等触发」专用色（v1.7）。
     * 原来这一档也走 WARN 红：真机面板 18 项里 16 项标红，用户第一眼就是"全坏了"，
     * 而其中 14 项只是还没碰到触发操作（hook 活性 hits=57 证明机制正常）。
     */
    static final int READY = 0xFF3B82F6;
    static final int GOLD = 0xFFF59E0B;

    /** 四个分组各一个强调色，视觉上分得开。 */
    static final int C_CHAT = 0xFF4A6CF7;
    static final int C_LOCAL = 0xFF0F9D58;
    static final int C_PLAY = 0xFFF59E0B;
    static final int C_SKIN = 0xFF7C5CFC;

    static int dp(Context ctx, float v) {
        float d = 1f;
        try {
            d = ctx.getResources().getDisplayMetrics().density;
        } catch (Throwable ignored) {
            // 用默认值
        }
        return (int) (v * d + 0.5f);
    }

    static int statusBarPx(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return ctx.getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) {
            // 继续往下
        }
        return dp(ctx, 24);
    }

    /**
     * 底部系统栏高度（导航栏 / 手势条）。
     *
     * targetSdk 35（Android 15 起强制 edge-to-edge）时窗口会画到导航栏下面，
     * 页面只留固定 26dp 会在三键导航的设备上被挡住最后一行 ⇒ 这里把系统栏高度补上。
     * 手势导航下该 dimen 通常只有 ~24dp，取不到就按 24dp 兜底。
     */
    static int navBarPx(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (id > 0) {
                int h = ctx.getResources().getDimensionPixelSize(id);
                if (h > 0) return h;
            }
        } catch (Throwable ignored) {
            // 继续往下
        }
        return dp(ctx, 24);
    }

    /** v1.7.31：把窗口切成 edge-to-edge（Android 15+ 强制，旧系统也统一），系统栏透明。 */
    static void edgeToEdge(android.app.Activity a) {
        edgeToEdge(a, dark);
    }

    /** v1.7.32：显式指定页面底色深浅；light 页面（如固定浅色的主题页）必须传 false。 */
    static void edgeToEdge(android.app.Activity a, boolean darkSurface) {
        try {
            if (a != null) edgeToEdge(a.getWindow(), darkSurface);
        } catch (Throwable ignored) { }
    }

    /** 把窗口底色也设成页面底色：API 28/29 状态栏透明后露出的就是这层，避免深色页顶部白条/白闪。 */
    static void windowBackground(android.app.Activity a, int color) {
        try {
            if (a != null && a.getWindow() != null) {
                a.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(color));
            }
        } catch (Throwable ignored) { }
    }

    static void edgeToEdge(android.view.Window w) {
        edgeToEdge(w, dark);
    }

    static void edgeToEdge(android.view.Window w, final boolean darkSurface) {
        try {
            if (w == null) return;
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
            } else if (Build.VERSION.SDK_INT >= 21) {
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            }
            if (Build.VERSION.SDK_INT >= 21) {
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
            }
            if (Build.VERSION.SDK_INT >= 29) {
                // 三键导航下系统默认给透明导航栏加一层对比遮罩，深色页面会被画成灰带
                w.setNavigationBarContrastEnforced(false);
            }
            applySystemBars(w, darkSurface);
            // Dialog 在 show() 之前 decor 可能还没 attach，getInsetsController() 返回 null；
            // attach 后再补一次，保证深色页面的状态栏/导航栏图标是浅色、浅色页面是深色。
            try {
                w.getDecorView().post(new Runnable() {
                    @Override public void run() { applySystemBars(w, darkSurface); }
                });
            } catch (Throwable ignored) { }
        } catch (Throwable ignored) {
            // 个别 ROM 的 window 实现会抛，退回普通布局
        }
    }

    private static void applySystemBars(android.view.Window w, boolean darkSurface) {
        try {
            if (w == null) return;
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController c = w.getInsetsController();
                if (c == null) return;
                int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(darkSurface ? 0 : mask, mask);
            } else if (Build.VERSION.SDK_INT >= 23) {
                View decor = w.getDecorView();
                int flags = decor.getSystemUiVisibility();
                int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) light |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                // API 28/29 没走 setDecorFitsSystemWindows(false)，系统栏区域露出的是
                // 窗口底色（上面 windowBackground 设的就是页面底色），图标按底色深浅选。
                flags = darkSurface ? (flags & ~light) : (flags | light);
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
            // 老 ROM 没有这些能力：保留主题默认图标颜色
        }
    }

    /**
     * v1.7.31：按真实系统栏 insets 补 padding（不再按 dimen 猜高度）。
     * pre-35 的窗口本来就把内容让开系统栏（insets=0，不重复留白）；
     * Android 15+ 强制 edge-to-edge 时由 listener 拿到非零 insets，内容不会被状态栏/导航栏盖住。
     */
    static void fitSystemBars(final View v, final int l, final int t, final int r, final int b) {
        v.setPadding(l, t, r, b);
        if (Build.VERSION.SDK_INT < 20) return;
        v.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(View view,
                    android.view.WindowInsets insets) {
                int il = 0, it = 0, ir = 0, ib = 0;
                try {
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets i = insets.getInsets(
                                android.view.WindowInsets.Type.systemBars()
                                        | android.view.WindowInsets.Type.displayCutout()
                                        | android.view.WindowInsets.Type.ime());
                        il = i.left; it = i.top; ir = i.right; ib = i.bottom;
                    } else {
                        il = insets.getSystemWindowInsetLeft();
                        it = insets.getSystemWindowInsetTop();
                        ir = insets.getSystemWindowInsetRight();
                        ib = insets.getSystemWindowInsetBottom();
                    }
                } catch (Throwable ignored) { }
                view.setPadding(l + il, t + it, r + ir, b + ib);
                return insets;
            }
        });
    }

    /**
     * 关掉系统的「强制深色」（Android 10+ 的 force dark）。
     *
     * 面板是自己画的浅色界面，代码里没写深色配色；系统在深色模式下会把浅色底强制反转，
     * 我们写死的文字色不跟着转 ⇒ 深色设备上会出现「浅字 + 浅底」。这一句让界面保持原色。
     */
    static void noForceDark(android.app.Activity a) {
        try {
            if (Build.VERSION.SDK_INT >= 29 && a != null && a.getWindow() != null) {
                a.getWindow().getDecorView().setForceDarkAllowed(false);
            }
        } catch (Throwable ignored) {
            // 老系统没有这个 API，忽略
        }
    }

    /** 面板是 Dialog 不是 Activity，同一个开关要按 Window 关一次。 */
    static void noForceDark(android.view.Window win) {
        try {
            if (Build.VERSION.SDK_INT >= 29 && win != null) {
                win.getDecorView().setForceDarkAllowed(false);
            }
        } catch (Throwable ignored) {
            // 老系统忽略
        }
    }

    static GradientDrawable round(Context ctx, int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    static GradientDrawable roundStroke(Context ctx, int color, float radiusDp,
                                        int strokeColor, float strokeDp) {
        GradientDrawable d = round(ctx, color, radiusDp);
        d.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        return d;
    }

    static LinearLayout column(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    // ── 结构 ────────────────────────────────────────────────────────────────

    /** 页面根：浅灰底 + 让开状态栏。 */
    static LinearLayout page(Context ctx) {
        LinearLayout root = column(ctx);
        root.setBackgroundColor(BG);
        // 紧凑版式（v1.7.27）：320dp 宽的小屏、横屏、左右分屏下 16dp 留白会让每行只剩半个字，
        // 这里按可用宽度自动收一档；dp 换算仍走 density，字体由系统缩放决定。
        int side = compact(ctx) ? 10 : 16;
        int pad = dp(ctx, side);
        fitSystemBars(root, pad, dp(ctx, compact(ctx) ? 10 : 16), pad,
                dp(ctx, compact(ctx) ? 16 : 26));
        return root;
    }

    /** 顶部渐变标题卡（不带账号小部件）。 */
    static LinearLayout hero(Context ctx, String title, String subtitle, String right) {
        return hero(ctx, title, subtitle, right, null, null);
    }

    /**
     * 顶部渐变标题卡：模块名 + 副标题 + 可选的右侧文字，
     * 右上角还能挂一个「当前登录微信」的小部件（圆头像 + 昵称）。
     */
    static LinearLayout hero(Context ctx, String title, String subtitle, String right,
                             android.graphics.Bitmap avatar, String accountName) {
        return hero(ctx, title, subtitle, right, avatar, accountName, null);
    }

    /** 带关闭按钮的版本：面板是全屏 Dialog，右上角给一个明确的出口。 */
    static LinearLayout hero(Context ctx, String title, String subtitle, String right,
                             android.graphics.Bitmap avatar, String accountName,
                             final Runnable onClose) {
        LinearLayout box = column(ctx);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{ACCENT, ACCENT_DEEP});
        bg.setCornerRadius(dp(ctx, 16));
        box.setBackground(bg);
        int pad = dp(ctx, 16);
        box.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 12);
        box.setLayoutParams(lp);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        t.setTextColor(Color.WHITE);
        t.getPaint().setFakeBoldText(true);
        t.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(t);

        // 右上角账号小部件：圆头像 + 昵称（拿不到就整块不显示，版本号在下一行）
        if (avatar != null && accountName != null && !accountName.isEmpty()) {
            top.addView(accountChip(ctx, avatar, accountName));
        }
        if (onClose != null) {
            TextView x = new TextView(ctx);
            x.setText("\u2715");
            x.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            x.setTextColor(0xE6FFFFFF);
            int xpad = dp(ctx, 8);
            x.setPadding(xpad, xpad, xpad, xpad);
            x.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onClose.run();
                }
            });
            top.addView(x);
        }
        box.addView(top);

        if (subtitle != null && !subtitle.isEmpty()) {
            LinearLayout line = new LinearLayout(ctx);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.BOTTOM);
            line.setPadding(0, dp(ctx, 6), 0, 0);

            TextView s = new TextView(ctx);
            s.setText(subtitle);
            s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            s.setTextColor(0xD9FFFFFF);
            s.setLineSpacing(dp(ctx, 3), 1f);
            s.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            line.addView(s);

            if (right != null && !right.isEmpty()) {
                TextView r = new TextView(ctx);
                r.setText(right);
                r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                r.setTextColor(0xCCFFFFFF);
                line.addView(r);
            }
            box.addView(line);
        }
        return box;
    }

    /** 账号小部件：圆头像 + 昵称，白字，右上角。 */
    private static LinearLayout accountChip(Context ctx, android.graphics.Bitmap avatar,
                                            String name) {
        LinearLayout chip = new LinearLayout(ctx);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);

        int size = dp(ctx, 32);
        android.widget.ImageView iv = new android.widget.ImageView(ctx);
        android.graphics.Bitmap round = WxAccount.circle(avatar, size);
        if (round != null) {
            iv.setImageBitmap(round);
        } else {
            iv.setImageBitmap(avatar);
        }
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(size, size);
        ilp.rightMargin = dp(ctx, 7);
        chip.addView(iv, ilp);

        TextView tv = new TextView(ctx);
        String shortName = name.length() > 10 ? name.substring(0, 10) + "…" : name;
        tv.setText(shortName);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTextColor(Color.WHITE);
        tv.getPaint().setFakeBoldText(true);
        chip.addView(tv);
        return chip;
    }

    /** 白色圆角卡片。 */
    /**
     * 面板底色：柔和的竖向渐变（v1.7）。
     *
     * 为什么不用纯色：卡片换成半透明玻璃后，底下若是纯色，玻璃的高光/描边几乎看不出来。
     * 渐变让"玻璃浮在液体上"这件事成立，而且不需要任何位图/模糊，零额外开销。
     */
    static android.graphics.drawable.Drawable pageBg(Context ctx) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                dark
                        ? new int[]{0xFF12161C, 0xFF0E1116, 0xFF0A0C10}
                        : new int[]{0xFFF7F8FB, 0xFFEFF2F7, 0xFFE9EDF4});
        g.setCornerRadius(0f);
        return g;
    }

    /** 是否用紧凑版式：小屏/横屏/分屏。判据用 dp，不看机型名。 */
    static boolean compact(Context ctx) {
        try {
            android.content.res.Configuration cf = ctx.getResources().getConfiguration();
            if (cf.screenWidthDp > 0 && cf.screenWidthDp < 360) return true;
            if (cf.screenHeightDp > 0 && cf.screenHeightDp < 620) return true;
        } catch (Throwable ignored) {
            // 判不出来按常规版式
        }
        return false;
    }

    static LinearLayout card(Context ctx) {
        LinearLayout c = column(ctx);
        // v1.7：液态玻璃（L0 伪玻璃档，全系统安全）。
        // 以前是 round(ctx, CARD, 14) 一块纯色圆角 —— 平板、没有厚度也没有边缘光。
        // 现在：半透明体色 + 顶部高光 + 底内阴影 + 1px 镜面描边，四层叠出来的"玻璃"。
        // 性能：shader 只在尺寸变化时重建（每帧重建是频闪的经典成因），每帧只有 3~4 个 drawRect。
        c.setBackground(Glass.of(dark ? Glass.BASE_DARK : Glass.BASE_LIGHT, 14f,
                dark ? 240 : 236, dp(ctx, 1)));
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                c.setElevation(dp(ctx, 1));
            } catch (Throwable ignored) {
                // 忽略
            }
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 12);
        c.setLayoutParams(lp);
        return c;
    }

    /** 折叠回调：面板用它把"收起/展开"记进配置，下次打开还是这个样子。 */
    interface Fold {
        void on(boolean open);
    }

    /**
     * 可折叠分区（v1.7.24）：标题行（强调色竖条 + 标题 + 摘要 + 箭头）+ 正文容器。
     *
     * 为什么需要：适配状态本来是 20 行文字，把面板前两屏全占了 —— 用户想找的开关要滚很久。
     * 收起后只留一行摘要（已命中/等触发/未适配），点一下展开，状态记在配置里。
     *
     * @return 正文容器：调用方把行加到这里，而不是加到卡片上
     */
    static LinearLayout collapsible(Context ctx, LinearLayout card, String title, String summary,
                                    int color, boolean open, final Fold fold) {
        final LinearLayout body = column(ctx);
        final LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(ctx, 14), dp(ctx, 14), dp(ctx, 14), dp(ctx, 6));

        View bar = new View(ctx);
        bar.setBackground(round(ctx, color, 2));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(ctx, 3), dp(ctx, 13));
        blp.rightMargin = dp(ctx, 7);
        head.addView(bar, blp);

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        t.setTextColor(color);
        t.getPaint().setFakeBoldText(true);
        head.addView(t);

        final TextView sum = new TextView(ctx);
        sum.setText(summary == null ? "" : summary);
        sum.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        sum.setTextColor(SUB);
        sum.setPadding(dp(ctx, 8), 0, dp(ctx, 8), 0);
        sum.setSingleLine(true);
        sum.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(sum, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView arrow = new TextView(ctx);
        arrow.setText(open ? "\u25BE" : "\u25B8");
        arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        arrow.setTextColor(SUB);
        head.addView(arrow);

        body.setVisibility(open ? View.VISIBLE : View.GONE);

        head.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean now = body.getVisibility() != View.VISIBLE;
                body.setVisibility(now ? View.VISIBLE : View.GONE);
                arrow.setText(now ? "\u25BE" : "\u25B8");
                try {
                    if (fold != null) fold.on(now);
                } catch (Throwable ignored) {
                    // 记不住就只影响下次的默认状态
                }
            }
        });
        card.addView(head);
        card.addView(body);
        return body;
    }

    /** 卡片里的小分组标题：左侧一根强调色竖条 + 彩色文字。 */
    static void section(Context ctx, LinearLayout card, String text, int color) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int top = dp(ctx, 14);
        row.setPadding(dp(ctx, 14), top, dp(ctx, 14), dp(ctx, 4));

        View bar = new View(ctx);
        bar.setBackground(round(ctx, color, 2));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(ctx, 3), dp(ctx, 13));
        blp.rightMargin = dp(ctx, 7);
        row.addView(bar, blp);

        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        t.setTextColor(color);
        t.getPaint().setFakeBoldText(true);
        row.addView(t);

        card.addView(row);
    }

    static TextView note(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTextColor(SUB);
        tv.setLineSpacing(dp(ctx, 2), 1f);
        tv.setPadding(dp(ctx, 4), dp(ctx, 2), dp(ctx, 4), dp(ctx, 8));
        return tv;
    }

    /** 卡片下沿的一条浅色分隔线。 */
    static void divider(Context ctx, LinearLayout card) {
        View v = new View(ctx);
        v.setBackgroundColor(LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(ctx, 0.7f)));
        lp.leftMargin = dp(ctx, 14);
        lp.rightMargin = dp(ctx, 14);
        card.addView(v, lp);
    }

    // ── 行 ──────────────────────────────────────────────────────────────────

    /** 开关行：标题 + 说明 + 着色的开关。 */
    static Switch switchRow(Context ctx, LinearLayout card, String label, String desc,
                            boolean checked, int accent, final Toggle toggle) {
        return switchRow(ctx, card, label, desc, checked, accent, null, toggle);
    }

    /**
     * 开关行（带角标，v1.7.27）。
     *
     * 为什么需要角标：开关是"用户意图"，适配状态是"这台机器上有没有对应 hook"，
     * 两者会冲突 —— 开关开着、功能却因为微信版本没适配而没挂上，用户看到绿开关
     * 却没有任何效果，这是最容易被当成"模块坏了"的一类反馈。
     * 回弹开关会让用户以为点不动；在行上标一句「当前微信版本未适配」才是诚实的做法。
     *
     * @param badge 非空时在标题右侧加一枚小角标（如「未适配」）
     */
    static Switch switchRow(Context ctx, LinearLayout card, String label, String desc,
                            boolean checked, int accent, String badge, final Toggle toggle) {
        LinearLayout row = row(ctx);
        LinearLayout texts = texts(ctx, label, desc, badge);
        row.addView(texts);

        final Switch sw = new Switch(ctx);
        sw.setChecked(checked);
        tintSwitch(sw, accent);
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                try {
                    toggle.on(on);
                } catch (Throwable ignored) {
                    // 设置失败不影响界面
                }
            }
        });
        row.addView(sw);
        // v1.7.26：整行可点。以前只有 Switch 本身能点，手机上那颗开关很小，
        // 点文字没反应是"面板不好用"里最常见的一条。
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    sw.toggle();          // 走 OnCheckedChangeListener，逻辑与点开关一致
                } catch (Throwable ignored) {
                    // 忽略
                }
            }
        });
        card.addView(row);
        divider(ctx, card);
        return sw;
    }

    /** 开关跟着分组强调色走（系统默认是绿色，跟我们的配色不搭）。 */
    static void tintSwitch(Switch sw, int accent) {
        if (Build.VERSION.SDK_INT < 21) return;
        try {
            sw.setThumbTintList(new ColorStateList(
                    new int[][]{
                            new int[]{android.R.attr.state_checked},
                            new int[]{}},
                    new int[]{color(accent), color(dark ? 0xFF8A929E : 0xFFFFFFFF)}));
            sw.setTrackTintList(new ColorStateList(
                    new int[][]{
                            new int[]{android.R.attr.state_checked},
                            new int[]{}},
                    new int[]{color(alpha(accent, 0.45f)),
                            color(dark ? 0xFF3A414C : 0xFFD8DBE2)}));
        } catch (Throwable ignored) {
            // 主题不支持就算了
        }
    }

    /** 可点行：标题 + 当前值 + 右箭头。 */
    static LinearLayout actionRow(Context ctx, LinearLayout card, String label, String value,
                                  int accent, final Runnable action) {
        LinearLayout row = row(ctx);
        row.addView(texts(ctx, label, value));

        TextView arrow = new TextView(ctx);
        arrow.setText("\u203A");
        arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        arrow.setTextColor(0xFFC2C6D0);
        row.addView(arrow);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    action.run();
                } catch (Throwable ignored) {
                    // 忽略
                }
            }
        });
        card.addView(row);
        divider(ctx, card);
        return row;
    }

    static void infoRow(Context ctx, LinearLayout card, String text, int color) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTextColor(color);
        tv.setLineSpacing(dp(ctx, 2), 1f);
        tv.setPadding(dp(ctx, 14), dp(ctx, 2), dp(ctx, 14), dp(ctx, 12));
        card.addView(tv);
    }

    /** 行标记：搜索过滤只认"真正的设置行"，不误伤分组标题与分隔线。 */
    private static final Object ROW_TAG = new Object();

    private static LinearLayout row(Context ctx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 14), dp(ctx, 11), dp(ctx, 14), dp(ctx, 11));
        row.setTag(ROW_TAG);
        return row;
    }

    static boolean isRow(View v) {
        return v != null && v.getTag() == ROW_TAG;
    }

    /** 取一棵视图里的全部文字（限深 4 层、最多 80 个 TextView，避免大卡片上白跑）。 */
    static String textOf(View v) {
        StringBuilder sb = new StringBuilder(64);
        collect(v, sb, 0, new int[]{80});
        return sb.toString();
    }

    private static void collect(View v, StringBuilder sb, int depth, int[] budget) {
        if (v == null || depth > 4 || budget[0] <= 0) return;
        if (v instanceof TextView) {
            budget[0]--;
            CharSequence t = ((TextView) v).getText();
            if (t != null) sb.append(t).append(' ');
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount() && budget[0] > 0; i++) {
                collect(g.getChildAt(i), sb, depth + 1, budget);
            }
        }
    }

    /**
     * 设置项搜索（v1.7.27）。
     *
     * 40+ 行只能滚是上一轮明确列出的短板。这里不做索引、不改版式：
     * 遍历已建好的视图树，按文字命中把不相关的**行**藏掉、整卡全不命中就藏卡；
     * 清空关键字全部还原。折叠卡（适配状态）里的行不是 ROW_TAG，所以整卡按有无命中处理，
     * 它们的折叠状态不会被这次过滤改坏。
     */
    static void filter(View root, String query) {
        if (!(root instanceof ViewGroup)) return;
        ViewGroup page = (ViewGroup) root;
        boolean on = query != null && !query.trim().isEmpty();
        String q = on ? query.trim().toLowerCase(java.util.Locale.ROOT) : "";
        for (int i = 0; i < page.getChildCount(); i++) {
            View cardV = page.getChildAt(i);
            if (!(cardV instanceof ViewGroup)) continue;
            ViewGroup card = (ViewGroup) cardV;
            if (!on) {
                card.setVisibility(View.VISIBLE);
                for (int j = 0; j < card.getChildCount(); j++) card.getChildAt(j).setVisibility(View.VISIBLE);
                continue;
            }
            String all = textOf(card).toLowerCase(java.util.Locale.ROOT);
            boolean cardHit = all.contains(q);
            card.setVisibility(cardHit ? View.VISIBLE : View.GONE);
            if (!cardHit) continue;
            for (int j = 0; j < card.getChildCount(); j++) {
                View child = card.getChildAt(j);
                if (!isRow(child)) continue;                  // 标题/说明/分隔线保持原样
                boolean hit = textOf(child).toLowerCase(java.util.Locale.ROOT).contains(q);
                child.setVisibility(hit ? View.VISIBLE : View.GONE);
            }
        }
    }

    private static LinearLayout texts(Context ctx, String label, String desc) {
        return texts(ctx, label, desc, null);
    }

    /**
     * 标题 + 可选角标 + 说明。
     *
     * 标题单独放进一个横向容器：角标要贴标题右侧，而说明必须换行到下面；
     * 以前把标题直接塞进列容器，想加角标就只能改结构（v1.7.26 试过 cast，直接 ClassCastException）。
     */
    private static LinearLayout texts(Context ctx, String label, String desc, String badge) {
        LinearLayout texts = column(ctx);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout titleLine = new LinearLayout(ctx);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView t = new TextView(ctx);
        t.setText(label);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        t.setTextColor(TEXT);
        titleLine.addView(t);

        if (badge != null && !badge.isEmpty()) {
            TextView tag = new TextView(ctx);
            tag.setText(badge);
            tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            tag.setTextColor(0xFFFFFFFF);
            tag.setBackground(round(ctx, GOLD, 4));
            tag.setPadding(dp(ctx, 5), dp(ctx, 1), dp(ctx, 5), dp(ctx, 1));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.leftMargin = dp(ctx, 6);
            titleLine.addView(tag, tlp);
        }
        texts.addView(titleLine);

        if (desc != null && !desc.isEmpty()) {
            TextView d = new TextView(ctx);
            d.setText(desc);
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            d.setTextColor(SUB);
            d.setLineSpacing(dp(ctx, 2), 1f);
            d.setPadding(0, dp(ctx, 2), dp(ctx, 6), 0);
            texts.addView(d);
        }
        return texts;
    }

    // ── 颜色小工具 ──────────────────────────────────────────────────────────

    static int color(int argb) {
        return argb;
    }

    static int alpha(int argb, float f) {
        int a = (int) (((argb >>> 24) & 0xFF) * f);
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    /** 状态圆点 + 文字，用于适配状态（三态：命中绿 / 已就位蓝 / 未适配红）。 */
    static TextView statusLine(Context ctx, int color, String name, String detail) {
        TextView tv = new TextView(ctx);
        boolean filled = color == OK || color == READY;
        tv.setText((filled ? "\u25CF " : "\u25CB ") + name + "  " + detail);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTextColor(color);
        tv.setLineSpacing(dp(ctx, 2), 1f);
        tv.setPadding(dp(ctx, 14), dp(ctx, 3), dp(ctx, 14), dp(ctx, 3));
        return tv;
    }

    /** 旧签名（true=命中绿 / false=未适配红），保留给还没改成三色的调用点。 */
    static TextView statusLine(Context ctx, boolean ok, String name, String detail) {
        return statusLine(ctx, ok ? OK : WARN, name, detail);
    }

    interface Toggle {
        void on(boolean value);
    }

    private Ui() {}
}

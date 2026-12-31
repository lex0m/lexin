package io.github.lex0m.lexin;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * 自动查看原图（v3 判定逻辑重写，版本号不变）。
 *
 * 历史教训：
 *   · v1：按混淆方法名挂点 —— 8.0.78 之后方法名没了，功能直接哑。
 *   · v2：页面停留期间每 600ms 扫视图树，见到「查看原图 / 原图」就点。
 *     收图侧按钮常驻 → 反复点；**发图预览页的「原图」是 checkbox** → 反复点等于开/关来回切。
 *   · v3（本版）把"什么时候该点"收紧成四条硬规则：
 *       ① 只在**图片类页面**观察（类名带 ImagePreview/Gallery/AlbumPreview/SendImg…，或锚点命中）；
 *       ② 每次进入页面**最多点 1 次**；之后只有"图片换了"（且距上次点击 ≥1.5s）才允许再点一次，
 *          整页上限 5 次；
 *       ③ 开关型控件（CompoundButton 及其子孙）**已勾选就一个字节都不动**，只勾不切；
 *       ④ 同一张图按"图片身份"记账，身份没变就绝不再点。
 *   身份优先用**位图内容采样哈希**（8×8 个采样点），硬件位图取不到像素时退回 drawable 身份。
 *
 * 另外补上浮层扫描：微信图片页的顶部/底部按钮有时是**独立窗口**（不在 Activity 的 decor 里），
 * 只看 decor 会永远扫不到 —— 现在 decor 没找到时会再扫一遍 WindowManagerGlobal 里的所有根视图。
 */
final class MediaSaver {

    private static final String T = "svc-media: ";

    /** 长标签按包含匹配（按钮文案会带括号/进度）；短标签必须**整串相等**，否则会把
     *  「已查看原图」「原图已发送」这类状态文字也当成按钮，反复点。 */
    private static final String[] LONG_LABELS = {"查看原图", "查看原视频"};
    private static final String[] EXACT_LABELS = {"原图", "原视频"};

    private static volatile String galleryName;

    private static volatile boolean armed;

    /** 每轮最多看多少个节点 / 多深（微信视图树很大，不能无脑全扫）。 */
    private static final int MAX_NODES = 3000;
    private static final int MAX_DEPTH = 26;

    /** 观察间隔：图片页元素出现得快，500ms 够用又不至于太耗电。 */
    private static final long POLL_MS = 500L;
    /** 一次停留最多观察多久（防呆：万一 pause 没来也不会一直扫）。 */
    private static final long PAGE_WATCH_MS = 5 * 60 * 1000L;
    /** 整页最多点几次（滑多张图时仍然生效，但有硬上限）。 */
    private static final int MAX_CLICKS_PER_PAGE = 3;
    /** 两次点击的最小间隔：给微信"换图/加载"留时间，避免把同一张图连点两次。 */
    private static final long MIN_GAP_MS = 1500L;

    // ── 观察状态（绑定到具体 Activity，避免"旧页面的观察把新页面挡掉"） ──
    private static volatile Activity watchAct;
    private static volatile boolean watching = false;
    private static volatile long watchStartedAt = 0L;
    private static volatile String lastPage = "?";

    // ── 点击状态（每页重置） ──
    private static volatile int clicksInPage = 0;
    /** 当前观察页是不是"发送预览"类页面（发图页的「原图」是勾选，天然只该点一次）。 */
    private static volatile boolean sendPage = false;
    /**
     * 已经处理过的发送页（v1.7.26 热修 2）。
     *
     * 发送页被重新 resume（弹过对话框、切回过微信）时，如果只靠 clicksInPage 记账，
     * 计数会被重置、于是又勾一次 —— 用户看到的就是"开关还在闪"。
     * 这里按 Activity 实例记账：同一个发送页只处理一次，生命周期内不再碰。
     */
    private static final java.util.Map<Activity, Boolean> SEND_DONE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Activity, Boolean>());
    private static volatile long lastClickAt = 0L;
    private static volatile int lastIdentity = 0;

    private static final int HIT = 1;
    private static final int HIT_TOGGLE = 2;

    static void install() {
        if (armed || Once.forever("media-cb")) return;
        Class<?> gallery = Anchors.cls(Anchors.GALLERY);
        if (gallery != null) galleryName = gallery.getName();
        try {
            Application app = (Application) Features.app;
            if (app == null) {
                Status.armed("自动查看原图", 0);
                return;
            }
            if (!Once.claimForever("media-cb")) return;
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityResumed(Activity act) {
                    try {
                        if (act == null) return;
                        String cn = act.getClass().getName();
                        lastPage = shortName(cn);
                        boolean viewer = looksLikeViewer(cn) || isGallery(act);
                        sendPage = cn.contains("SendImg") || cn.contains("ImgSelect")
                                || cn.contains("ImgProxy");
                        remember(viewer);
                        if (!viewer) {
                            // 不是图片类页面：**不观察**。旧版在所有页面轮询，既费电又容易误点。
                            if (watchAct == act) stopWatch();
                            return;
                        }
                        if (!Prefs.onDefault(Prefs.K_MEDIA)) {
                            if (watchAct == act) stopWatch();
                            return;
                        }
                        startWatch(act);
                    } catch (Throwable ignored) {
                        // 仅外观
                    }
                }

                @Override public void onActivityCreated(Activity a, android.os.Bundle b) { }
                @Override public void onActivityStarted(Activity a) { }

                @Override
                public void onActivityPaused(Activity a) {
                    // 只有被观察的那个页面真正离开时才停
                    if (watchAct == a) stopWatch();
                }

                @Override public void onActivityStopped(Activity a) { }
                @Override public void onActivitySaveInstanceState(Activity a, android.os.Bundle b) { }
                @Override public void onActivityDestroyed(Activity a) {
                    if (watchAct == a) stopWatch();
                }
            });
            armed = true;
            Status.armed("自动查看原图", 1);
            Status.note("自动查看原图", "每张图首次打开时切原图");
            Log.d(T + "armed on " + galleryName);
        } catch (Throwable t) {
            Status.armed("自动查看原图", 0);
        }
    }

    // ── 页面识别 ─────────────────────────────────────────────────────────────

    /** 类名特征（微信这几类页面长期保持这些词根，改版也很少全改）。 */
    private static boolean looksLikeViewer(String cn) {
        if (cn == null) return false;
        return cn.contains("ImagePreview") || cn.contains("Gallery")
                || cn.contains("AlbumPreview") || cn.contains("SendImg")
                || cn.contains("ImgPreview") || cn.contains("MediaPreview")
                || cn.contains("ImageViewer") || cn.contains("ImgSelect");
    }

    /** 画廊页判定：运行期可能是锚点类的子类，按父类链匹配。 */
    private static boolean isGallery(Activity act) {
        String want = galleryName;
        if (act == null || want == null) return false;
        Class<?> k = act.getClass();
        while (k != null && k != Object.class) {
            if (want.equals(k.getName())) return true;
            k = k.getSuperclass();
        }
        return false;
    }

    private static String shortName(String full) {
        if (full == null) return "?";
        int i = full.lastIndexOf('.');
        int j = i > 0 ? full.lastIndexOf('.', i - 1) : -1;
        return j >= 0 ? full.substring(j + 1) : full;
    }

    /** 最近若干个页面（去重、保序、最多 5 个），以及有没有识别出图片页。 */
    private static final java.util.LinkedHashSet<String> seenPages = new java.util.LinkedHashSet<>();
    private static volatile boolean gallerySeen = false;

    private static void remember(boolean viewer) {
        try {
            if (viewer) gallerySeen = true;
            synchronized (seenPages) {
                seenPages.remove(lastPage);
                seenPages.add(lastPage);
                while (seenPages.size() > 5) {
                    java.util.Iterator<String> it = seenPages.iterator();
                    it.next();
                    it.remove();
                }
            }
        } catch (Throwable ignored) {
            // 诊断信息本身不该影响功能
        }
    }

    // ── 观察循环 ─────────────────────────────────────────────────────────────

    private static void stopWatch() {
        watching = false;
        watchAct = null;
    }

    private static void startWatch(final Activity act) {
        if (act == null) return;
        if (watching && watchAct == act) return;
        final View decor;
        try {
            decor = act.getWindow() == null ? null : act.getWindow().getDecorView();
        } catch (Throwable t) {
            return;
        }
        if (decor == null) return;
        if (sendPage && SEND_DONE.containsKey(act)) {
            // 这个发送页已经勾过原图了：不再观察，避免任何形式的二次切换
            stopWatch();
            return;
        }
        // 换页面 = 新的一次观察：计数与"已处理身份"全部重置
        stopWatch();
        clicksInPage = 0;
        lastClickAt = 0L;
        lastIdentity = 0;
        watching = true;
        watchAct = act;
        watchStartedAt = System.currentTimeMillis();
        Log.event(T + "watch " + shortName(act.getClass().getName()));
        Status.note("自动查看原图", "观察中 · " + shortName(act.getClass().getName()));

        final Runnable[] self = new Runnable[1];
        self[0] = new Runnable() {
            @Override
            public void run() {
                try {
                    if (!watching || watchAct != act || act.isFinishing()
                            || System.currentTimeMillis() - watchStartedAt > PAGE_WATCH_MS) {
                        if (watchAct == act) stopWatch();
                        return;
                    }
                    if (decor.getWindowVisibility() == View.VISIBLE && decor.isShown()) {
                        int r = scanAndClick(decor);
                        if (r == HIT || r == HIT_TOGGLE) {
                            Status.hit("自动查看原图");
                            Status.note("自动查看原图",
                                    (r == HIT_TOGGLE ? "已勾选原图" : "已切到原图")
                                            + " · 本页 " + clicksInPage + " 次");
                            Log.d(T + "click kind=" + r + " page=" + lastPage
                                    + " n=" + clicksInPage);
                        }
                        // 注意：**不要每轮都改 note** —— Status.note 会触发状态推送节流(2s)，
                        // 每 500ms 写一次等于一直推广播。只在点击/换页时更新。
                    }
                    decor.postDelayed(self[0], POLL_MS);
                } catch (Throwable ignored) {
                    if (watchAct == act) stopWatch();
                }
            }
        };
        decor.postDelayed(self[0], 300L);
    }

    // ── 扫描与点击 ───────────────────────────────────────────────────────────

    /** 先在页面 decor 里找；找不到再扫所有窗口（微信有些按钮在独立浮层里）。 */
    private static int scanAndClick(View decor) {
        View hit = find(decor, 0, new int[]{0});
        if (hit == null) hit = findInWindows();
        if (hit == null) return 0;

        android.widget.CompoundButton toggle = asToggle(hit);
        if (toggle != null && toggle.isChecked()) return 0;   // 原图已开：绝不再点

        long now = System.currentTimeMillis();
        if (now - lastClickAt < MIN_GAP_MS) return 0;         // 刚点过，等微信换图/加载
        if (clicksInPage >= MAX_CLICKS_PER_PAGE) return 0;    // 整页上限

        View image = biggestImage(hit.getRootView(), 0, new int[]{0}, null);
        int id = identity(image, hit);
        if (id != 0 && id == lastIdentity) return 0;          // 同一张图，身份没变

        if (!Safe.allow("orig", 1500L, 400)) return 0;        // 服务端降噪（只在实际点击时消耗）

        // 勾选型控件必须点**它自己**：点外层行有时只是选中/打开预览，状态不会变，
        // 结果就是"看着点了、下轮还是未勾选"→ 再点 → 用户看到开关在闪。
        View target = toggle != null ? toggle : clickableSelfOrParent(hit);
        if (target == null) return 0;
        lastClickAt = now;
        lastIdentity = id;
        clicksInPage++;
        boolean ok;
        try {
            ok = target.performClick();
        } catch (Throwable t) {
            return 0;
        }
        Log.event(T + "click kind=" + (toggle != null ? "toggle" : "button")
                + " send=" + sendPage + " ok=" + ok + " page=" + lastPage);
        if (toggle != null) {
            // 勾选型：一次就够。立刻停止本页观察 —— 即使微信随后把勾选状态刷回去了，
            // 也不会再点第二次（"一闪一闪"就是这么来的）。
            stopWatch();
            return HIT_TOGGLE;
        }
        if (sendPage) {
            // 发送预览页同样只处理一次；用户自己想关原图是用户的事，模块不再插手。
            Activity a = watchAct;
            if (a != null) SEND_DONE.put(a, Boolean.TRUE);
            stopWatch();
        }
        return HIT;
    }

    /** 图片身份：位图采样哈希优先（能区分不同图片、不受 drawable 复用影响）。 */
    private static int identity(View image, View hit) {
        int hash = 0;
        if (image instanceof ImageView) {
            try {
                Drawable d = ((ImageView) image).getDrawable();
                if (d instanceof BitmapDrawable) {
                    Bitmap bm = ((BitmapDrawable) d).getBitmap();
                    if (bm != null && !bm.isRecycled() && bm.getConfig() != Bitmap.Config.HARDWARE) {
                        int w = bm.getWidth();
                        int h = bm.getHeight();
                        if (w > 0 && h > 0) {
                            hash = 17;
                            for (int i = 0; i < 8; i++) {
                                for (int j = 0; j < 8; j++) {
                                    int x = Math.min(w - 1, (int) ((i + 0.5f) * w / 8f));
                                    int y = Math.min(h - 1, (int) ((j + 0.5f) * h / 8f));
                                    hash = hash * 31 + bm.getPixel(x, y);
                                }
                            }
                        }
                    } else if (d != null) {
                        hash = System.identityHashCode(d);       // 硬件位图：退回 drawable 身份
                    }
                } else if (d != null) {
                    hash = System.identityHashCode(d);
                }
            } catch (Throwable ignored) {
                // 取不到就算 0，交给时间闸门兜底
            }
        }
        if (hash == 0 && hit != null) hash = System.identityHashCode(hit);
        return hash;
    }

    /** 扫所有窗口的根视图（浮层按钮）。取不到就返回 null，不影响主路径。 */
    private static View findInWindows() {
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            java.lang.reflect.Method getInstance = wmg.getMethod("getInstance");
            Object inst = getInstance.invoke(null);
            java.lang.reflect.Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object list = f.get(inst);
            if (!(list instanceof java.util.List)) return null;
            for (Object o : new java.util.ArrayList<Object>((java.util.List<?>) list)) {
                if (!(o instanceof View)) continue;
                View r = (View) o;
                if (!r.isShown()) continue;
                View hit = find(r, 0, new int[]{0});
                if (hit != null) return hit;
            }
        } catch (Throwable ignored) {
            // 浮层扫描是补充手段，失败不影响
        }
        return null;
    }

    /** 深度优先找候选：可见、可用、文案匹配的 TextView。 */
    private static View find(View v, int depth, int[] budget) {
        if (v == null || depth > MAX_DEPTH || budget[0] > MAX_NODES) return null;
        budget[0]++;
        try {
            if (v instanceof TextView && v.isShown() && v.isEnabled()) {
                CharSequence t = ((TextView) v).getText();
                if (t != null) {
                    boolean toggleLike = asToggle(v) != null;
                    if (toggleLike ? matchesLoose(t.toString()) : matches(t.toString())) {
                        if (clickableSelfOrParent(v) != null) return v;
                    }
                }
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View r = find(g.getChildAt(i), depth + 1, budget);
                    if (r != null) return r;
                }
            }
        } catch (Throwable ignored) {
            // 继续找
        }
        return null;
    }

    /** 找视图树里面积最大的可见 ImageView（当前这张图）。 */
    private static View biggestImage(View v, int depth, int[] budget, View best) {
        if (v == null || depth > MAX_DEPTH || budget[0] > MAX_NODES) return best;
        budget[0]++;
        try {
            if (v instanceof ImageView && v.isShown()) {
                int area = v.getWidth() * v.getHeight();
                int bestArea = best == null ? 0 : best.getWidth() * best.getHeight();
                if (area > bestArea) best = v;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    best = biggestImage(g.getChildAt(i), depth + 1, budget, best);
                }
            }
        } catch (Throwable ignored) {
            // 继续
        }
        return best;
    }

    /** 这个控件（或它的祖先）是不是开关型控件。 */
    private static android.widget.CompoundButton asToggle(View v) {
        View cur = v;
        for (int i = 0; i < 5 && cur != null; i++) {
            if (cur instanceof android.widget.CompoundButton) {
                return (android.widget.CompoundButton) cur;
            }
            Object parent = cur.getParent();
            cur = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    /** 开关型控件的文案允许包含匹配（"原图(1.2M)"），是否动作由勾选状态决定。 */
    private static boolean matchesLoose(String s) {
        if (s == null) return false;
        String t = s.trim();
        for (String l : LONG_LABELS) if (t.contains(l)) return true;
        for (String l : EXACT_LABELS) if (t.contains(l)) return true;
        return false;
    }

    /** 长标签包含匹配；短标签整串相等（避免状态文字被当成按钮）。 */
    private static boolean matches(String s) {
        if (s == null) return false;
        String t = s.trim();
        for (String l : LONG_LABELS) if (t.contains(l)) return true;
        for (String l : EXACT_LABELS) if (t.equals(l)) return true;
        return false;
    }

    private static View clickableSelfOrParent(View v) {
        View cur = v;
        for (int i = 0; i < 4 && cur != null; i++) {
            if (cur.isClickable()) return cur;
            Object parent = cur.getParent();
            cur = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    private MediaSaver() {}
}

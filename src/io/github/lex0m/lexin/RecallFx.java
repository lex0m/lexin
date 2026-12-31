package io.github.lex0m.lexin;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 撤回动效（v1.7.28）：把「被撤回的消息」从屏幕上**消散**掉，再以半透明 + 徽标的形态留在原位。
 *
 * <p>为什么加这个：上一版防撤回是"瞬间变半透明 + 贴一个胶囊"，视觉上像画面跳了一下；
 * 参考的实现（抖音 @蓝悠 的演示、以及腾讯自己的专利 CN112035206A「消息撤回时在目标区域
 * 播放目标动画，动画对象数量与区域长度成正比」）都是**先播放一段覆盖在气泡上的动画、
 * 再删除/保留消息**。这里把"动画"这一段补上，并且动画结束后不删除，而是落到防撤回的留档态。
 *
 * <h3>两条硬约束（都是上一版踩过的）</h3>
 * <ol>
 *   <li><b>视图树里只允许出现框架类</b>：{@link AntiRecall#makeTag} 用 {@link BitmapDrawable}
 *       而不是自绘 Drawable，就是为了不在微信的 overlay 里留下一个 {@code io.github.lex0m.lexin.*}
 *   的对象。这里的粒子同样是<b>把每一帧画进一张 Bitmap</b>，树里只有一个 BitmapDrawable。</li>
 *   <li><b>不能把 UI 线程占住</b>：捕获一帧气泡 → 按 4~6dp 切成格子 → 每帧只做几百次
 *       {@code drawBitmap(srcRect → dstRect)}，420ms 内 12 帧，单帧 &lt; 2ms。</li>
 * </ol>
 *
 * <h3>三种模式</h3>
 * <ul>
 *   <li>{@link #OFF}：旧行为（直接半透明 + 徽标）；</li>
 *   <li>{@link #FADE}：气泡整体淡出到半透明（最省，低端机推荐）；</li>
 *   <li>{@link #DISSOLVE}：粒子消散（默认，视频里的效果）。</li>
 * </ul>
 *
 * <p>失败一律退到 {@link #FADE}，再失败返回 false 由调用方立刻打标记 —— 动效永远不能
 * 影响"消息有没有被保住"这件事。
 */
final class RecallFx {

    static final String K_ANIM = "recall_anim";
    static final int OFF = 0;
    static final int FADE = 1;
    static final int DISSOLVE = 2;

    /** 动效总时长；12 帧 ≈ 35ms/帧。 */
    private static final long DURATION = 420L;
    private static final int FRAMES = 12;
    /** 粒子格边长（dp）：越小越细，绘制次数越多。 */
    private static final float CELL_DP = 5f;
    /** 捕获上限：超过就按比例缩小，避免一张气泡吃掉几 MB。 */
    private static final int MAX_SIDE = 360;

    /** 每个行当前在跑的清理器（WeakHashMap：行被回收后自动消失）。 */
    private static final Map<View, Runnable> RUNNING =
            Collections.synchronizedMap(new WeakHashMap<View, Runnable>());

    private static final Handler UI = new Handler(Looper.getMainLooper());

    static int mode() {
        try {
            int v = Storage.num(K_ANIM, DISSOLVE);
            return (v < OFF || v > DISSOLVE) ? DISSOLVE : v;
        } catch (Throwable t) {
            return DISSOLVE;
        }
    }

    /** 面板上的三档文案。 */
    static String modeLabel() {
        switch (mode()) {
            case OFF: return "关闭（直接半透明）";
            case FADE: return "淡出（省电）";
            default: return "粒子消散（默认）";
        }
    }

    /** 取消某一行正在跑的动效（行被复用 / 标记被清掉时必须调）。 */
    static void cancel(View row) {
        Runnable clean;
        synchronized (RUNNING) {
            clean = RUNNING.remove(row);
        }
        if (clean != null) {
            try {
                clean.run();
            } catch (Throwable ignored) {
                // 清理失败不能影响宿主
            }
        }
    }

    /**
     * 播放动效。
     *
     * @param done 动效结束（或取消）后在 UI 线程回调；由调用方在这里落最终状态
     * @return true = 已接管（调用方不要再立刻改透明度）；false = 没播，调用方按旧路径处理
     */
    static boolean play(final View row, final View content, final Runnable done) {
        if (row == null || content == null || done == null) return false;
        int m = mode();
        if (m == OFF) return false;
        if (m == DISSOLVE && dissolve(row, content, done)) return true;
        return fade(row, content, done);
    }

    // ── 淡出 ────────────────────────────────────────────────────────────────

    private static boolean fade(final View row, final View content, final Runnable done) {
        try {
            final float from = content.getAlpha();
            android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(
                    from, AntiRecall.RECALL_ALPHA);
            a.setDuration(200L);
            a.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(android.animation.ValueAnimator anim) {
                    try {
                        content.setAlpha((Float) anim.getAnimatedValue());
                    } catch (Throwable ignored) {
                        // 仅外观
                    }
                }
            });
            a.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator a) {
                    if (RUNNING.remove(row) != null) done.run();
                }
            });
            RUNNING.put(row, new Runnable() {
                @Override public void run() {
                    try { a.cancel(); } catch (Throwable ignored) { }
                    try { content.setAlpha(from); } catch (Throwable ignored) { }
                }
            });
            a.start();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ── 粒子消散 ────────────────────────────────────────────────────────────

    private static boolean dissolve(final View row, final View content, final Runnable done) {
        Bitmap src = null;
        Bitmap frameLocal = null;
        try {
            int w = content.getWidth();
            int h = content.getHeight();
            if (w <= 0 || h <= 0 || !row.isAttachedToWindow()) {
                note("尺寸未就绪 " + w + "x" + h);
                return false;
            }

            // 1) 捕获。先抓气泡本身；**抓出来是空的就退到整行再裁**（v1.7.30）。
            //    真机反馈"气泡闪一下直接显示最后效果"，最可能就是内容视图对软件 Canvas
            //    画不出东西（硬件层/自定义 View），粒子全是透明的，气泡却被藏了 420ms。
            src = capture(content, w, h, row, content);
            if (src == null) {
                note("捕获为空 " + w + "x" + h);
                return false;
            }
            final int cw = src.getWidth();
            final int chh = src.getHeight();

            // 2) 一帧图：每帧原地重画（只分配一张，结束时回收）
            frameLocal = Bitmap.createBitmap(cw, chh, Bitmap.Config.ARGB_8888);
            final Bitmap frame = frameLocal;
            final Canvas fc = new Canvas(frame);
            final BitmapDrawable out = new BitmapDrawable(row.getResources(), frame);
            out.setBounds(place(row, content, cw, chh));
            row.getOverlay().add(out);

            final Bitmap source = src;
            final int W = cw, H = chh;
            final float density = row.getResources().getDisplayMetrics().density;
            final int cell = Math.max(3, (int) (CELL_DP * density));
            final int cols = Math.max(1, (W + cell - 1) / cell);
            final int rows = Math.max(1, (H + cell - 1) / cell);
            final long start = android.os.SystemClock.uptimeMillis();

            // 3) 先把第 0 帧画出来再藏原视图：顺序反了就是"先空一下再出现"。
            drawFrame(fc, source, W, H, cols, rows, cell, 0f);
            final float prevAlpha = content.getAlpha();
            content.setAlpha(0f);

            final Runnable[] tick = new Runnable[1];
            final Bitmap frameRef = frame;
            final int[] drawn = {1};
            final Runnable clean = new Runnable() {
                @Override public void run() {
                    UI.removeCallbacks(tick[0]);
                    try { row.getOverlay().remove(out); } catch (Throwable ignored) { }
                    try { source.recycle(); } catch (Throwable ignored) { }
                    try { frameRef.recycle(); } catch (Throwable ignored) { }
                    // 先把透明度还原；成功路径上 done() 会再设成 RECALL_ALPHA
                    try { content.setAlpha(prevAlpha); } catch (Throwable ignored) { }
                }
            };
            tick[0] = new Runnable() {
                @Override
                public void run() {
                    try {
                        if (!row.isAttachedToWindow()) {
                            note("行脱离窗口，取消（已画 " + drawn[0] + " 帧）");
                            cancel(row);
                            return;
                        }
                        long elapsed = android.os.SystemClock.uptimeMillis() - start;
                        float p = Math.min(1f, elapsed / (float) DURATION);
                        drawFrame(fc, source, W, H, cols, rows, cell, p);
                        out.invalidateSelf();
                        drawn[0]++;
                        if (p < 1f) {
                            UI.postDelayed(this, 35L);
                            return;
                        }
                        // 结束：撤掉粒子，交给调用方落"半透明 + 徽标"
                        synchronized (RUNNING) { RUNNING.remove(row); }
                        clean.run();
                        note("粒子 " + W + "x" + H + " · " + drawn[0] + " 帧 · "
                                + (android.os.SystemClock.uptimeMillis() - start) + "ms");
                        done.run();
                    } catch (Throwable t) {
                        note("动画异常 " + t.getClass().getSimpleName() + "，退回静态");
                        cancel(row);
                    }
                }
            };
            RUNNING.put(row, clean);
            UI.postDelayed(tick[0], 24L);
            return true;
        } catch (Throwable t) {
            // 任何一步失败都退回淡出；再不行就交给调用方直接打标记
            try { if (frameLocal != null) frameLocal.recycle(); } catch (Throwable ignored) { }
            try { if (src != null) src.recycle(); } catch (Throwable ignored) { }
            try { cancel(row); } catch (Throwable ignored) { }
            note("失败 " + t.getClass().getSimpleName() + "，退回淡出");
            return false;
        }
    }

    /**
     * 抓一帧气泡位图（v1.7.30）。
     *
     * <p>先 `content.draw()`；如果画出来整张都是透明（硬件层 / 自绘 View 在软件 Canvas 上
     * 不落地），改为画**整行**再按气泡在行内的矩形裁一块 —— 行是一定画得出来的，
     * 代价是粒子会带一点行背景，但比"什么都没有"好。
     */
    private static Bitmap capture(View content, int w, int h, View row, View contentForRect) {
        float scale = Math.min(1f, MAX_SIDE / (float) Math.max(w, h));
        int cw = Math.max(1, (int) (w * scale));
        int chh = Math.max(1, (int) (h * scale));

        Bitmap direct = null;
        try {
            direct = Bitmap.createBitmap(cw, chh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(direct);
            c.scale(scale, scale);
            content.draw(c);
            if (!blank(direct)) return direct;
        } catch (Throwable ignored) {
            // 退整行
        }
        try { if (direct != null) direct.recycle(); } catch (Throwable ignored) { }

        // 退路：画整行 + 裁剪
        try {
            int rw = row.getWidth();
            int rh = row.getHeight();
            if (rw <= 0 || rh <= 0 || (long) rw * rh > 4_000_000L) return null;
            Bitmap full = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888);
            row.draw(new Canvas(full));
            Rect r = place(row, contentForRect, w, h);
            // 行内矩形夹一下，防止越界抛异常
            int left = Math.max(0, Math.min(r.left, rw - 1));
            int top = Math.max(0, Math.min(r.top, rh - 1));
            int right = Math.max(left + 1, Math.min(r.right, rw));
            int bottom = Math.max(top + 1, Math.min(r.bottom, rh));
            Bitmap crop = Bitmap.createBitmap(full, left, top, right - left, bottom - top);
            full.recycle();
            if (blank(crop)) {
                crop.recycle();
                return null;
            }
            // 缩到上限内
            float sc = Math.min(1f, MAX_SIDE / (float) Math.max(crop.getWidth(), crop.getHeight()));
            if (sc >= 1f) return crop;
            int tw = Math.max(1, (int) (crop.getWidth() * sc));
            int th = Math.max(1, (int) (crop.getHeight() * sc));
            Bitmap scaled = Bitmap.createScaledBitmap(crop, tw, th, true);
            crop.recycle();
            return scaled;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 抽样判断一张图是不是全透明（画失败时就是这个样子）。 */
    private static boolean blank(Bitmap b) {
        try {
            int w = b.getWidth();
            int h = b.getHeight();
            for (int i = 1; i <= 4; i++) {
                for (int j = 1; j <= 4; j++) {
                    int px = b.getPixel(Math.min(w - 1, w * i / 5), Math.min(h - 1, h * j / 5));
                    if ((px >>> 24) != 0) return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 把结果写进状态面板的「撤回动效」行，用户不用抓 logcat 也能看到卡在哪一步。 */
    private static void note(String s) {
        try {
            Status.armed("撤回动效", 1);
            Status.note("撤回动效", s);
        } catch (Throwable ignored) {
            // 仅诊断
        }
    }

    /**
     * 把气泡按格子画成一帧粒子。
     *
     * <p>运动模型（对齐视频里的观感）：越小的格子飘得越远；整体向下沉、向两侧散；
     * 每个格子的启动时间与寿命带确定性抖动（用坐标做种子，同一帧重算结果一致）。
     * 透明度按 (1-t)^1.2 衰减，衰减到 0 的格子直接跳过 —— 单帧最多几百次 drawBitmap。
     */
    private static void drawFrame(Canvas c, Bitmap src, int w, int h,
                                  int cols, int rows, int cell, float p) {
        c.drawColor(0, PorterDuff.Mode.CLEAR);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        // 复用两个 Rect：一帧最多几百个格子，别每格 new 两个（GC 抖动会直接变成掉帧）
        Rect s = new Rect();
        Rect d = new Rect();
        float cx = w / 2f;
        for (int gx = 0; gx < cols; gx++) {
            for (int gy = 0; gy < rows; gy++) {
                int x = gx * cell;
                int y = gy * cell;
                int cw = Math.min(cell, w - x);
                int ch = Math.min(cell, h - y);
                if (cw <= 0 || ch <= 0) continue;
                int seed = (gx * 73856093) ^ (gy * 19349663);
                float jitter = ((seed >>> 8) & 0xFF) / 255f;      // 0..1
                // 启动延迟：0~35% 时长；寿命：55%~90%
                float delay = 0.35f * jitter;
                float life = 0.55f + 0.35f * (((seed >>> 16) & 0xFF) / 255f);
                float t = (p - delay) / life;
                s.set(x, y, x + cw, y + ch);
                if (t <= 0f) {
                    paint.setAlpha(255);
                    d.set(x, y, x + cw, y + ch);
                    c.drawBitmap(src, s, d, paint);
                    continue;
                }
                if (t >= 1f) continue;
                float alpha = (float) Math.pow(1f - t, 1.2f) * 255f;
                if (alpha < 6f) continue;
                // 水平：离中心越远飘得越多；垂直：先微抬再下落（重力感）
                float dx = (x + cw / 2f - cx) * 0.55f * t
                        + (((seed >>> 24) & 0x3F) - 31) * 0.06f * cell * t;
                float dy = -(float) Math.sin(Math.PI * t) * cell * 0.9f
                        + t * t * cell * 2.6f;
                int l = Math.round(x + dx);
                int tp = Math.round(y + dy);
                d.set(l, tp, l + cw, tp + ch);
                paint.setAlpha((int) alpha);
                c.drawBitmap(src, s, d, paint);
            }
        }
    }

    /** 气泡在行坐标系里的矩形（与 {@link AntiRecall#attachTag} 同一套算法）。 */
    private static Rect place(View row, View content, int cw, int chh) {
        int[] rowLoc = new int[2];
        int[] cLoc = new int[2];
        row.getLocationInWindow(rowLoc);
        content.getLocationInWindow(cLoc);
        int left = cLoc[0] - rowLoc[0];
        int top = cLoc[1] - rowLoc[1];
        return new Rect(left, top, left + cw, top + chh);
    }

    private RecallFx() {}
}

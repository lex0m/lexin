package io.github.lex0m.lexin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 防撤回（双向）。
 *
 * 拦截：微信收到「对方撤回」时会把原消息改写成一条系统提示。我们在 sysmsg 解析结果里
 * 抹掉 $.sysmsg.$type，微信就不认这条撤回指令 —— 原消息原样留在列表里。
 *
 * 标记：被撤回的消息压暗，并在**气泡旁边**贴一个小胶囊标签标出方向。
 * 标签用 ViewOverlay 画（不参与布局、不挤压气泡），并且画之前会做一次矩形相交判定 ——
 * 只有在不压住气泡的空白处才画，压住就退到另一侧，两侧都放不下就不画（只压暗）。
 * 这是 v1.1 修掉的问题：v1.0 把标签居中贴到行上，正好盖在原消息上面。
 *
 * 记录只存「会话+消息id+方向」，不存任何消息内容，且写进微信自己的配置里 ——
 * 磁盘上不留模块专属文件。
 */
final class AntiRecall {

    private static final String T = "svc-recall: ";
    /** 诊断：每个回调只打前几条，避免刷屏。 */
    private static final java.util.concurrent.atomic.AtomicInteger CB_LOG =
            new java.util.concurrent.atomic.AtomicInteger();
    private static void cbLog(String where) {
        if (CB_LOG.get() > 200) return;
        CB_LOG.incrementAndGet();
        Log.d(T + "cb " + where);
    }

    private static final String TYPE_KEY = ".sysmsg.$type";
    private static final String NEW_MSG_ID = ".sysmsg.revokemsg.newmsgid";
    private static final String REPLACE_MSG = ".sysmsg.revokemsg.replacemsg";
    private static final String SESSION_KEY = ".sysmsg.revokemsg.session";
    private static final String REVOKE_TYPE = "revokemsg";
    private static final String SELF_MARK = "你撤回";

    private static final String F_SVR_ID = "field_msgSvrId";
    private static final String F_TALKER = "field_talker";
    private static final String VIEWITEMS_PKG = S.WX_P1;

    private static final char KEY_SEP = '\u001F';
    /** 被撤回的消息压暗到这个透明度：能看出「变淡了」，文字仍然看得清。 */
    static final float RECALL_ALPHA = 0.55f;
    private static final String BADGE_OTHER = "对方撤回";
    private static final String BADGE_SELF = "自己撤回";
    /** 记录上限：超了按最久没用过的丢，避免无限长。 */
    private static final int MAX_ENTRIES = 300;
    private static final String STORE_KEY = "rl";

    /** 组合键 -> true=我方撤回 / false=对方撤回。LRU 有上限。 */
    private static final Map<String, Boolean> recalled =
            Collections.synchronizedMap(new LinkedHashMap<String, Boolean>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) {
                    return size() > MAX_ENTRIES;
                }
            });

    /** 行 -> 它当前绑定的组合键。 */
    private static final Map<View, String> bound =
            Collections.synchronizedMap(new WeakHashMap<View, String>());
    /** 行 -> 已应用的标记，便于复用前精确还原。 */
    /** 数据库层拦下的撤回：msgId -> 是否自己发起（该层拿不到 talker/svrId）。 */
    private static final Map<Long, Boolean> blockedIds = new java.util.concurrent.ConcurrentHashMap<>();
    /** 行 -> 它当前绑定的 msgId（数据库兜底按这个匹配）。 */
    /** 行 -> 当前绑定的消息对象（只用来判方向，弱引用，随行回收）。 */
    /** 撤回发生时刻（key -> 时间戳），给"换行对象后补播动效"用。 */
    private static final Map<String, Long> recalledAt =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 已经为哪个 key 播过动效（同一个 key 只演一次）。 */
    private static final java.util.Set<String> animDone =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    private static final Map<View, Object> boundMsg =
            Collections.synchronizedMap(new WeakHashMap<View, Object>());

    private static final Map<View, Long> boundId =
            Collections.synchronizedMap(new WeakHashMap<View, Long>());

    private static final Map<View, Mark> marked =
            Collections.synchronizedMap(new WeakHashMap<View, Mark>());

    private static final class Mark {
        View content;
        boolean selfRecall;
        float previousAlpha = 1f;
        Drawable tag;
        /** 行原本的底部内边距（-1 = 没改过），给标签腾地方时临时加大。 */
        int paddingBottom = -1;
    }

    private static volatile boolean scheduled = false;
    private static volatile long lastSave = 0L;
    /** 落盘串行化：撤回密集时别每次 new 线程、也别并发写同一个键。 */
    private static final java.util.concurrent.ExecutorService SAVER =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "s" + Integer.toHexString((int) (System.nanoTime() & 0xFFF)));
                    t.setDaemon(true);
                    return t;
                }
            });

    // ── 记录读写 ────────────────────────────────────────────────────────────

    /** 撤回记录存宿主配置里（key:talker 0x1F svrId，值：0/1 方向）。 */
    private static void persist(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastSave < 1500L) {
            if (scheduled) return;
            scheduled = true;
        } else {
            lastSave = now;
        }
        SAVER.execute(new Runnable() {
            @Override
            public void run() {
                scheduled = false;
                try {
                    StringBuilder sb = new StringBuilder(4096);
                    synchronized (recalled) {
                        for (Map.Entry<String, Boolean> e : recalled.entrySet()) {
                            sb.append(e.getValue() ? '1' : '0').append(e.getKey()).append('\n');
                        }
                    }
                    Storage.setStr(STORE_KEY, sb.toString());
                } catch (Throwable ignored) {
                    // 尽力而为
                }
            }
        });
    }

    private static void restore() {
        try {
            String blob = Storage.str(STORE_KEY, "");
            if (blob == null || blob.isEmpty()) return;
            int n = 0;
            for (String line : blob.split("\n")) {
                if (line.length() < 2) continue;
                recalled.put(line.substring(1), line.charAt(0) == '1');
                if (++n >= MAX_ENTRIES) break;
            }
            Log.d(T + "restored " + n);
        } catch (Throwable ignored) {
            // 尽力而为
        }
    }

    // ── 安装 ────────────────────────────────────────────────────────────────

    static void install() {
        // v1.7.24：同一代加载器上装过就不再重复挂（热生效/补装会重复调用）
        if (Once.done("recall", Features.epoch())) return;
        restore();
        boolean core = hookSysmsg();
        boolean direct = hookRevokeHandler();
        // ★ 两条路**都挂**，不再"绑定器成功就不挂兜底"。
        //
        // 8.0.80 实测：`jo.b#h` 能挂上（armed=1），但运行期一次都没被调用
        // （hits 恒 0）—— 微信换了行绑定路径，老方法还在只是没人调。
        // 以前 mark!=0 就跳过适配器兜底，于是两条路一起哑掉，撤回标记永远画不出来。
        // 现在两条都挂，谁真的被调用算谁的（同一次绑定重复 mark 是幂等的）。
        boolean binderOk = hookBinder();
        int adapterOk = hookAdapters();
        int mark = (binderOk || adapterOk > 0) ? 1 : 0;
        boolean any = core || direct;
        // v1.6：挂载数如实记（sysmsg 上游 + doRevokeMsg 下游 + 行标记），
        // 是否真的生效看 Probe 的命中数，不再用一个布尔概括全部。
        Status.armed("消息防撤回", (core ? 1 : 0) + (direct ? 1 : 0));
        Status.armed("撤回标记", mark);
        Status.note("撤回标记", "绑定器 " + (binderOk ? "已挂" : "未挂")
                + " · 适配器 " + adapterOk + " 个");
        Status.note("消息防撤回", any
                ? ("撤回已在本地失效" + (direct ? "（直接拦 doRevokeMsg）" : "（sysmsg 抹类型）"))
                : "当前微信版本未适配");
        if (any || mark > 0) Once.mark("recall", Features.epoch());
    }

    /**
     * 数据库兜底拦下一条撤回时调用（{@link DbGuard}）。
     * 这一层只有 msgId，没有 talker/svrId，所以单独记一张表，绑定时按 msgId 匹配。
     */
    static void onBlocked(long msgId, boolean self) {
        if (msgId <= 0) return;
        if (blockedIds.size() > 500) blockedIds.clear();
        blockedIds.put(msgId, self);
        Log.d(T + "blocked id=" + msgId + " self=" + self);
        // 气泡标记依赖行绑定 hook（8.0.80 上没被调用），先给一个稳定的可见反馈。
        toastBlocked(self);
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    java.util.List<View> hit = new ArrayList<>();
                    synchronized (boundId) {
                        for (Map.Entry<View, Long> e : boundId.entrySet()) {
                            if (e.getValue() != null && e.getValue() == msgId) hit.add(e.getKey());
                        }
                    }
                    Boolean sf = blockedIds.get(msgId);
                    for (View v : hit) mark(v, sf != null && sf, true);
                } catch (Throwable ignored) {
                    // 仅外观
                }
            }
        });
    }

    private static volatile long lastToast = 0L;

    /** 拦下撤回时弹一条轻提示（限速 1 秒，避免连发刷屏）。 */
    private static void toastBlocked(final boolean self) {
        long now = System.currentTimeMillis();
        if (now - lastToast < 1000L) return;
        lastToast = now;
        try {
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (Features.app == null) return;
                        android.widget.Toast.makeText(Features.app,
                                self ? "乐信：已拦截自己的撤回" : "乐信：已拦截一条撤回",
                                android.widget.Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {
                        // 提示失败不影响拦截
                    }
                }
            });
        } catch (Throwable ignored) {
            // 同上
        }
    }

    /** 刚发生（1.5 秒内）且还没演过动效的撤回 → 允许补播一次。 */
    private static boolean freshRecall(String key) {
        if (key == null) return false;
        Long t = recalledAt.get(key);
        if (t == null) return false;
        if (System.currentTimeMillis() - t > 1500L) return false;
        if (!animDone.add(key)) return false;        // 已经演过：不再重复
        return true;
    }

    /** 撤回后，把屏幕上已经画出这条消息的行全部重刷一遍标记（方向以本次事件为准）。 */
    private static void onRecalled(final String key, final boolean selfRecall) {
        if (key != null) {
            recalledAt.put(key, System.currentTimeMillis());
            if (recalledAt.size() > 200) recalledAt.clear();
        }
        persist(false);
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    List<View> hits = new ArrayList<>();
                    synchronized (bound) {
                        for (Map.Entry<View, String> e : bound.entrySet()) {
                            if (key.equals(e.getValue())) hits.add(e.getKey());
                        }
                    }
                    for (View v : hits) {
                        // 方向：优先信消息自己的 field_isSend（下游 doRevokeMsg 分不清方向），
                        // 拿不到才用事件里的标记。
                        Object m = boundMsg.get(v);
                        Boolean sent = isSend(m);
                        boolean dir = sent != null ? sent : selfRecall;
                        if (dir && !Prefs.onDefault(Prefs.K_RECALL_SELF)) continue;
                        // 已标错方向的行先清掉再按正确方向重贴，且不重播动画。
                        Mark existing = marked.get(v);
                        if (existing != null && existing.selfRecall != dir) {
                            clearMark(v);
                            mark(v, dir, false);
                        } else {
                            mark(v, dir, freshRecall(key));
                        }
                    }
                } catch (Throwable ignored) {
                    // 仅外观
                }
            }
        });
    }

    // ── 拦截：收到的撤回 ────────────────────────────────────────────────────

    /**
     * 直接拦微信自己的撤回处理器 doRevokeMsg（v1.5.2）。
     *
     * 以前只拦上游 sysmsg 解析（抹 {@code $.sysmsg.$type}）。8.0.80 上那条不再是必经路径
     * —— 解析结果里不带 revokemsg，本地消息照样被改写成「xx撤回了一条消息」。
     * 开源实现（yylsping/wechat-anti-recall）用的就是这个下游节点：
     * 签名 {@code g(String talker, long serverId, p0 envelope, String, String, String) -> void}，
     * 方法体里有 {@code doRevokeMsg revokeFlag=} 日志。在它动本地消息之前跳出去，
     * 协议事件已经收到、只是不执行本地破坏体，原消息原样保留。
     */
    private static boolean hookRevokeHandler() {
        List<Class<?>> list = Anchors.all(Anchors.REVOKE_HANDLER);
        int n = 0;
        for (final Class<?> c : list) {
            for (final Method m : c.getDeclaredMethods()) {
                if (m.getReturnType() != void.class) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length != 6 || pt[0] != String.class || pt[1] != long.class) continue;
                try {
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                cbLog("revoke");
                                if (!Prefs.onDefault(Prefs.K_RECALL)) return;
                                Status.hit("消息防撤回");      // 真被调用到了：这是 8.0.80 上最关键的证据
                                Object talker = p.args[0];
                                Object svrId = p.args[1];
                                if (talker instanceof String && svrId instanceof Number) {
                                    String key = makeKey((String) talker, String.valueOf(svrId));
                                    synchronized (recalled) {
                                        if (!recalled.containsKey(key)) {
                                            // 下游 doRevokeMsg 看不出方向，先按"对方"记；
                                            // 行绑定时会用消息自己的 field_isSend 纠正。
                                            recalled.put(key, false);
                                            onRecalled(key, false);
                                        }
                                    }
                                }
                                p.setResult(null);      // 原消息不改写
                            } catch (Throwable ignored) {
                                // 不打扰宿主
                            }
                        }
                    });
                    n++;
                } catch (Throwable ignored) {
                    // 下一个重载
                }
            }
        }
        Log.d(T + "doRevokeMsg armed -> " + n);
        return n > 0;
    }

    private static boolean hookSysmsg() {
        Class<?> parser = Anchors.cls(Anchors.SYSMSG);
        if (parser == null) {
            Log.d(T + "sysmsg anchor missing");
            return false;
        }
        Method parse = Silent.method(parser, "d", String.class, String.class, String.class);
        if (parse == null) {
            Log.d(T + "sysmsg method missing");
            return false;
        }
        XposedBridge.hookMethod(parse, new XC_MethodHook() {
            @Override
            @SuppressWarnings("unchecked")
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    cbLog("sysmsg");
                    Object res = param.getResult();
                    if (!(res instanceof Map)) return;
                    Map<String, Object> map = (Map<String, Object>) res;
                    if (!REVOKE_TYPE.equals(map.get(TYPE_KEY))) return;
                    if (!Prefs.onDefault(Prefs.K_RECALL)) return;
                    Status.hit("消息防撤回");          // 上游解析器命中（与下游各记各的）

                    Object newId = map.get(NEW_MSG_ID);
                    if (newId == null) return;
                    Object session = map.get(SESSION_KEY);
                    String key = makeKey(session == null ? "" : String.valueOf(session),
                            String.valueOf(newId));

                    Object repl = map.get(REPLACE_MSG);
                    boolean selfRecall = repl != null && String.valueOf(repl).contains(SELF_MARK);
                    recalled.put(key, selfRecall);
                    // ★ v1.7.29：自己撤回也拦。
                    //   以前这里对 self 不清 type（注释写的是"微信自己就有提示，别叠两个"），
                    //   但结果是**自己撤回完全没变化**：微信照常把本地消息改写成
                    //   「你撤回了一条消息」，气泡消失，动效与徽标都没有机会出现。
                    //   现在两个方向走同一条路：清 type → 消息保留 → onRecalled 触发动效。
                    //   代价是自己撤回后不再有微信原生的「重新编辑」入口（它挂在被删的那条提示上），
                    //   所以面板给了「自己撤回也保留」开关（默认开），关掉后自己撤回仍按微信原生删除。
                    if (!selfRecall || Prefs.onDefault(Prefs.K_RECALL_SELF)) {
                        map.put(TYPE_KEY, null);
                    }
                    onRecalled(key, selfRecall);
                } catch (Throwable ignored) {
                    // 不打扰宿主的解析结果
                }
            }
        });
        Log.d(T + "sysmsg armed -> " + parser.getName());
        return true;
    }

    // ── 标记路径一：聊天行绑定器（版本表命中时最准） ────────────────────────

    private static boolean hookBinder() {
        Class<?> binder = Anchors.cls(Anchors.CHAT_BINDER);
        if (binder == null) return false;
        int hooked = 0;
        for (final Method m : binder.getDeclaredMethods()) {
            if (!"h".equals(m.getName()) || m.getParameterTypes().length != 6) continue;
            try {
                m.setAccessible(true);
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            cbLog("binder");
                            View row = rowOf(param.args[0]);
                            if (row == null) return;
                            Object msg = findMsg(param.args[1], 2);
                            if (msg == null) {
                                Object pos = param.args[2];
                                if (pos instanceof Number) {
                                    msg = msgFromAdapter(param.thisObject,
                                            ((Number) pos).intValue());
                                }
                            }
                            bind(row, msg);
                            Status.hit("撤回标记");        // 真画到行上才算命中
                        } catch (Throwable ignored) {
                            // 仅外观
                        }
                    }
                });
                hooked++;
            } catch (Throwable ignored) {
                // 下一个重载
            }
        }
        Log.d(T + "binder hooked=" + hooked);
        return hooked > 0;
    }

    // ── 标记路径二：框架适配器（类名随版本变，但框架 API 不变） ─────────────

    /**
     * 兜底路径（v1.6 重写）：只用微信自己的适配器类，**不再挂 framework 的
     * BaseAdapter / RecyclerView.Adapter**。
     *
     * 以前挂的是 `android.widget.BaseAdapter#getView` 和
     * `androidx.recyclerview.widget.RecyclerView$Adapter#onBindViewHolder` —— 这两个是全 App
     * 所有列表的公共入口，属于"一眼就能看出被 hook"的热方法，收益只是给撤回消息贴个标签。
     * 现在只在微信侧的适配器类层次里找同名方法；找不到就算「撤回标记」未适配（少一个外观功能，
     * 不增加检测面）。
     */
    private static int hookAdapters() {
        int n = 0;
        for (final Class<?> c : Anchors.all(Anchors.CHAT_ADAPTER)) {
            adapterName = c.getName();
            for (final Method m : wxMethods(c)) {
                final String name = m.getName();
                if (!"onBindViewHolder".equals(name) && !"getView".equals(name)
                        && !isBindByShape(m)) continue;
                try {
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!isChatAdapter(param.thisObject)) return;
                                if ("getView".equals(name)) {
                                    Object pos = param.args.length > 0 ? param.args[0] : null;
                                    Object row = param.getResult();
                                    if (!(row instanceof View) || !(pos instanceof Number)) return;
                                    bind((View) row, msgFromAdapter(param.thisObject,
                                            ((Number) pos).intValue()));
                                } else {
                                    Object holder = param.args.length > 0 ? param.args[0] : null;
                                    Object pos = param.args.length > 1 ? param.args[1] : null;
                                    if (holder == null || !(pos instanceof Number)) return;
                                    View row = holderItemView(holder);
                                    if (row == null) return;
                                    Object msg = findMsg(holder, 2);
                                    if (msg == null) {
                                        msg = msgFromAdapter(param.thisObject,
                                                ((Number) pos).intValue());
                                    }
                                    bind(row, msg);
                                }
                                Status.hit("撤回标记");
                            } catch (Throwable ignored) {
                                // 仅外观
                            }
                        }
                    });
                    n++;
                } catch (Throwable ignored) {
                    // 下一个
                }
            }
        }
        Log.d(T + "wx adapter hooks=" + n);
        return n;
    }

    /**
     * 按**签名**认行绑定方法，不认名字。
     *
     * 8.0.80 把 `onBindViewHolder(ViewHolder,int)` 改名成了 `O`（mapping 实测：
     * {@code k#O(Landroidx/recyclerview/widget/k3;, I)V}），代码里只按名字找 ⇒
     * 这条兜底路径一次都没挂上过，`撤回标记` 永远「已挂载未命中」。
     * 签名不会被混淆改掉，所以按签名找。
     */
    private static boolean isBindByShape(Method m) {
        if (m.getReturnType() != void.class) return false;
        Class<?>[] pt = m.getParameterTypes();
        if (pt.length != 2) return false;
        if (pt[1] != int.class) return false;
        if (pt[0].isPrimitive()) return false;
        return looksLikeViewHolder(pt[0]);
    }

    /**
     * 「ViewHolder 形状」：构造器吃一个 View，或者能拿到 itemView。
     *
     * 不能按类名认 —— 微信把自带的 androidx 也一起混淆了：8.0.80 里
     * `RecyclerView$ViewHolder` 实际叫 `androidx.recyclerview.widget.k3`
     * （方法 `addFlags`/`flagRemovedAndOffsetPosition` 能对上）。
     * 按形状认，版本漂移也不怕。
     */
    private static boolean looksLikeViewHolder(Class<?> k) {
        Class<?> c = k;
        while (c != null && c != Object.class) {
            try {
                for (java.lang.reflect.Constructor<?> ct : c.getDeclaredConstructors()) {
                    Class<?>[] ps = ct.getParameterTypes();
                    if (ps.length >= 1 && View.class.isAssignableFrom(ps[0])) return true;
                }
            } catch (Throwable ignored) {
                // 继续
            }
            try {
                for (Field f : c.getDeclaredFields()) {
                    if (View.class.isAssignableFrom(f.getType())) return true;
                }
            } catch (Throwable ignored) {
                // 继续
            }
            c = c.getSuperclass();
        }
        return false;
    }

    /**
     * 只要微信自己声明的那些方法：类层级往上走，遇到 android./androidx./java. 就停。
     * 这样永远不会把 framework 的公共方法挂上。
     */
    private static List<Method> wxMethods(Class<?> c) {
        List<Method> out = new ArrayList<>();
        Class<?> k = c;
        while (k != null && k != Object.class) {
            String n = k.getName();
            if (!n.startsWith("com.tencent.")) break;
            try {
                Collections.addAll(out, k.getDeclaredMethods());
            } catch (Throwable ignored) {
                // 拿不到就继续往上
            }
            k = k.getSuperclass();
        }
        return out;
    }

    /** 这个适配器是不是聊天列表：类名对上锚点即可（字符串比较，开销可以忽略）。 */
    private static boolean isChatAdapter(Object adapter) {
        if (adapter == null) return false;
        String want = adapterName;
        if (want == null) return false;
        // 运行期实例可能是锚点类的子类（8.0.x 常见），只比等值会全部漏掉
        Class<?> k = adapter.getClass();
        while (k != null && k != Object.class) {
            if (want.equals(k.getName())) return true;
            k = k.getSuperclass();
        }
        return false;
    }

    private static volatile String adapterName;

    private static View holderItemView(Object holder) {
        try {
            Field f = firstFieldOfType(holder.getClass(), View.class);
            Object v = f == null ? null : f.get(holder);
            if (v instanceof View) return (View) v;
        } catch (Throwable ignored) {
            // 继续往下
        }
        try {
            Method m = Silent.anyMethod(holder.getClass(), "getItemView");
            Object v = Silent.call(m, holder);
            if (v instanceof View) return (View) v;
        } catch (Throwable ignored) {
            // 忽略
        }
        return rowOf(holder);
    }

    /** 取这个类（沿父类链）里第一个指定类型的字段：行的 View / ViewHolder 的 itemView 都靠它。 */
    private static Field firstFieldOfType(Class<?> owner, Class<?> type) {
        Class<?> c = owner;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() == type) {
                    try {
                        f.setAccessible(true);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    return f;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    // ── 行的绑定与标记 ──────────────────────────────────────────────────────

    private static void bind(View row, Object msg) {
        // 行会被 RecyclerView 复用：先判断"是不是同一条消息又绑了一次"。
        // ★ v1.7.30：微信在撤回后会刷新列表，同一条消息常常在同一行上**二次绑定**。
        //   以前这里无条件 clearMark → RecallFx.cancel()，正在播的消散被掐断，
        //   用户看到的就是"气泡闪一下、直接变成最后效果"。同消息重绑必须保留现有标记/动效。
        String boundKey = msg == null ? null : keyOf(msg);
        String prevKey = bound.get(row);
        if (boundKey != null && boundKey.equals(prevKey) && marked.containsKey(row)) {
            boundMsg.put(row, msg);
            return;
        }
        clearMark(row);
        if (msg == null || !Prefs.onDefault(Prefs.K_RECALL)) return;
        String key = boundKey;
        bound.put(row, key);
        boundMsg.put(row, msg);
        Long mid = msgIdOf(msg);
        if (mid != null) boundId.put(row, mid);
        Boolean byId = mid == null ? null : blockedIds.get(mid);
        if (byId != null) {
            // 数据库层拦下的撤回：UI 没收到任何"被撤回"信号，标记只能靠这里补
            mark(row, byId, false);      // 这条是数据库兜底补的旧撤回，滚动回来不该再演一遍
            return;
        }
        Boolean self;
        synchronized (recalled) {
            self = recalled.get(key);
        }
        if (self != null) {
            // v1.7.29：方向以**消息自己的 field_isSend** 为准 —— 下游 doRevokeMsg 只有一个
            // 布尔可记，自己撤回会被先记成"对方"。这里顺手把表纠正回来，重绑定时就用对的方向。
            Boolean sent = isSend(msg);
            if (sent != null && sent != self) {
                synchronized (recalled) {
                    recalled.put(key, sent);
                }
                self = sent;
            }
            // 两个方向都贴（对方=红「对方撤回」/ 自己=蓝「自己撤回」）；
            // 自己这条受「自己撤回也保留」开关控制。
            // v1.7.30：如果这条撤回是刚刚发生的（1.5 秒内），且这一行还没演过，
            // 就在**新绑定的行**上补播一次动效 —— 微信换行对象时动效不会丢。
            if (!self || Prefs.onDefault(Prefs.K_RECALL_SELF)) {
                mark(row, self, freshRecall(key));
            }
        }
    }

    /** 消息方向：field_isSend（1=自己发的）。拿不到返回 null。 */
    private static Boolean isSend(Object msg) {
        if (msg == null) return null;
        try {
            Field f = Silent.fieldDeep(msg.getClass(), "field_isSend");
            if (f == null) return null;
            Object v = Silent.get(f, msg);
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof Number) return ((Number) v).intValue() != 0;
        } catch (Throwable ignored) {
            // 没有这个字段就按事件的方向
        }
        return null;
    }

    /** 取消息对象的 field_msgId（数据库兜底按它匹配）。 */
    private static Long msgIdOf(Object msg) {
        if (msg == null) return null;
        try {
            Field f = Silent.fieldDeep(msg.getClass(), "field_msgId");
            if (f == null) return null;
            Object v = Silent.get(f, msg);
            if (v instanceof Number) return ((Number) v).longValue();
        } catch (Throwable ignored) {
            // 没有这个字段就退化成旧路径
        }
        return null;
    }

    /**
     * 给一行打「已撤回」标记。
     *
     * @param animate 只有**当次真的发生了撤回**才播动效（v1.7.28）：
     *                行重新绑定（滚动回来、切会话回来）只是恢复静态标记，再演一遍动画
     *                会变成"每次滑回来都抽搐一下"。
     */
    private static void mark(View row, boolean selfRecall, boolean animate) {
        if (row == null || marked.containsKey(row)) return;
        View content = contentOf(row);
        if (content == null) return;
        final Mark m = new Mark();
        m.content = content;
        m.selfRecall = selfRecall;
        m.previousAlpha = content.getAlpha();
        marked.put(row, m);
        if (animate) {
            try {
                if (RecallFx.play(row, content, new Runnable() {
                    @Override
                    public void run() {
                        settle(row, m, true);
                    }
                })) {
                    return;             // 动效接管：结束时由 settle() 落最终状态
                }
            } catch (Throwable ignored) {
                // 动效失败就退回瞬间态
            }
        }
        settle(row, m, animate);
    }

    /**
     * 动效结束（或不需要动效）后的静态态：半透明 + 胶囊。
     *
     * @param fade 只有"当次撤回"才让胶囊淡入；滚动回来恢复静态标记时直接显示，
     *             否则每次滑回来胶囊都会闪一下。
     */
    private static void settle(View row, Mark m, boolean fade) {
        try {
            if (row == null || m == null || marked.get(row) != m) return;   // 行已被复用/标记已清
            if (m.content == null) return;
            m.content.setAlpha(RECALL_ALPHA);
            if (m.tag == null) {
                m.tag = attachTag(row, m.content, m.selfRecall);
                if (m.tag != null && fade) fadeIn(m.tag);
            }
        } catch (Throwable ignored) {
            // 仅外观
        }
    }

    /** 胶囊淡入（160ms）。只对框架的 BitmapDrawable 调 setAlpha，树里不出现模块类。 */
    private static void fadeIn(final android.graphics.drawable.Drawable tag) {
        try {
            tag.setAlpha(0);
            android.animation.ValueAnimator a = android.animation.ValueAnimator.ofInt(0, 255);
            a.setDuration(160L);
            a.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(android.animation.ValueAnimator anim) {
                    try {
                        tag.setAlpha((Integer) anim.getAnimatedValue());
                    } catch (Throwable ignored) {
                        // 仅外观
                    }
                }
            });
            a.start();
        } catch (Throwable ignored) {
            try { tag.setAlpha(255); } catch (Throwable ignored2) { }
        }
    }

    private static void clearMark(View row) {
        Mark m = marked.remove(row);
        try { RecallFx.cancel(row); } catch (Throwable ignored) { }
        if (m == null) return;
        try {
            if (m.content != null) m.content.setAlpha(m.previousAlpha);
        } catch (Throwable ignored) {
            // 仅外观
        }
        try {
            if (m.tag != null) row.getOverlay().remove(m.tag);
        } catch (Throwable ignored) {
            // 仅外观
        }
        try {
            if (m.paddingBottom >= 0) {
                row.setPadding(row.getPaddingLeft(), row.getPaddingTop(),
                        row.getPaddingRight(), m.paddingBottom);
            }
        } catch (Throwable ignored) {
            // 仅外观
        }
    }

    /**
     * 把「已撤回」胶囊贴在**气泡正下方**。
     *
     * 版式（v1.1 最终版）：
     *   行底部临时加一段内边距（只加高度，不挤压气泡），腾出标签的位置；
     *   标签水平居中于气泡、垂直紧贴气泡下沿。
     *
     * 为什么要临时加内边距：overlay 画在行内部、会被行边界裁掉，
     * 行原来几乎没有气泡以下的空间，直接往气泡下面画是看不见的。
     *
     * 为什么位置不再飘：所有尺寸都在绘制前重新量一次，量不到就等下一帧重来；
     * 以前是拿"绑定那一刻"的旧尺寸算，切窗口重排后就会跑到别处去。
     */
    private static Drawable attachTag(final View row, final View bubble, final boolean selfRecall) {
        try {
            Context ctx = row.getContext();
            final android.graphics.drawable.Drawable tag = makeTag(ctx,
                    selfRecall ? BADGE_SELF : BADGE_OTHER,
                    Color.WHITE, selfRecall ? 0xFF3B82F6 : 0xFFE5484D);
            final int gap = dp(ctx, 3);
            final int want = gap * 2 + tag.getIntrinsicHeight();

            final int[] tries = {0};
            Runnable place = new Runnable() {
                @Override
                public void run() {
                    try {
                        if (++tries[0] > 12) return;          // 最多重试十来帧，别无限重投
                        Mark now = marked.get(row);
                        if (now == null || now.tag != tag) return;
                        if (row.getParent() == null) return;

                        // 还没量好就等下一帧，别拿 0 尺寸算
                        if (row.getWidth() <= 0 || row.getHeight() <= 0) {
                            row.postDelayed(this, 100L);
                            return;
                        }

                        // 腾地方：只动底边距
                        if (row.getPaddingBottom() < want) {
                            if (now.paddingBottom < 0) now.paddingBottom = row.getPaddingBottom();
                            row.setPadding(row.getPaddingLeft(), row.getPaddingTop(),
                                    row.getPaddingRight(), want);
                            row.postDelayed(this, 60L);
                            return;
                        }

                        int[] rowLoc = new int[2];
                        int[] bubLoc = new int[2];
                        row.getLocationInWindow(rowLoc);
                        bubble.getLocationInWindow(bubLoc);
                        int bl = bubLoc[0] - rowLoc[0];
                        int bt = bubLoc[1] - rowLoc[1];
                        int bw = bubble.getWidth();
                        int bh = bubble.getHeight();
                        if (bw <= 0 || bh <= 0) {
                            row.postDelayed(this, 100L);
                            return;
                        }
                        Rect b = new Rect(bl, bt, bl + bw, bt + bh);

                        int tw = tag.getIntrinsicWidth();
                        int th = tag.getIntrinsicHeight();
                        int rw = row.getWidth();
                        int rh = row.getHeight();

                        // 水平：居中于气泡（夹在行内）
                        int x = b.left + (b.width() - tw) / 2;
                        x = Math.max(gap, Math.min(x, rw - gap - tw));
                        // 垂直：紧贴气泡下沿
                        int y = b.bottom + gap;
                        if (y + th > rh - 1) y = Math.max(0, rh - th - 1);

                        tag.setBounds(x, y, x + tw, y + th);
                        row.getOverlay().remove(tag);
                        row.getOverlay().add(tag);
                    } catch (Throwable ignored) {
                        // 仅外观
                    }
                }
            };
            row.post(place);
            return tag;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean overlaps(int x, int y, int w, int h, Rect b) {
        return x < b.right && x + w > b.left && y < b.bottom && y + h > b.top;
    }

    private static int dp(Context ctx, int v) {
        try {
            return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
        } catch (Throwable ignored) {
            return v * 2;
        }
    }

    /**
     * overlay 上画的小胶囊。
     *
     * 用 BitmapDrawable 而不是自绘 Drawable —— 挂在微信视图树上的东西只允许是框架类，
     * 一个模块自己的 Drawable 子类留在行视图的 overlay 里，等于把名字写脸上。
     */
    private static android.graphics.drawable.BitmapDrawable makeTag(
            Context ctx, String text, int fg, int bg) {
        float density = 1f;
        try {
            density = ctx.getResources().getDisplayMetrics().scaledDensity;
        } catch (Throwable ignored) {
            // 用默认值
        }
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(fg);
        paint.setTextSize(9f * density);
        paint.setFakeBoldText(true);

        float padH = 6f * density;
        int w = (int) Math.ceil(paint.measureText(text) + padH * 2) + 2;
        int h = (int) Math.ceil(paint.getTextSize() * 1.7f) + 2;
        float radius = 7f * density;

        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                w, h, android.graphics.Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setColor(bg);
        canvas.drawRoundRect(new RectF(0, 0, w, h), radius, radius, bgPaint);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = h / 2f - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(text, padH, baseline, paint);

        return new android.graphics.drawable.BitmapDrawable(ctx.getResources(), bmp);
    }

    // ── 反射小工具 ──────────────────────────────────────────────────────────

    private static String makeKey(String talker, String svrId) {
        return (talker == null ? "" : talker) + KEY_SEP + svrId;
    }

    private static String keyOf(Object msg) {
        try {
            Field fTalker = Silent.fieldDeep(msg.getClass(), F_TALKER);
            Field fId = Silent.fieldDeep(msg.getClass(), F_SVR_ID);
            Object talker = Silent.get(fTalker, msg);
            Object id = Silent.get(fId, msg);
            if (!(id instanceof Number)) return null;
            return makeKey(talker == null ? "" : String.valueOf(talker),
                    String.valueOf(((Number) id).longValue()));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 气泡/内容容器（不是整行）。 */
    private static View contentOf(View row) {
        try {
            Object holder = row.getTag();
            if (holder != null) {
                Method m = Silent.anyMethod(holder.getClass(), "getMainContainerView");
                if (m != null) {
                    Object v = Silent.call(m, holder);
                    if (v instanceof View) return (View) v;
                }
            }
        } catch (Throwable ignored) {
            // 继续往下
        }
        return findTagged(row);
    }

    /** 兜底：从深到浅找带 viewitems 标记的可见视图。 */
    private static View findTagged(View v) {
        try {
            Object tag = v.getTag();
            if (tag != null
                    && tag.getClass().getName().startsWith(VIEWITEMS_PKG)
                    && v.getVisibility() == View.VISIBLE) {
                return v;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View r = findTagged(g.getChildAt(i));
                    if (r != null) return r;
                }
            }
        } catch (Throwable ignored) {
            // 继续往下
        }
        return null;
    }

    private static Object findMsg(Object value, int depth) {
        if (value == null || depth < 0) return null;
        String msgClass = msgClassName;
        if (msgClass == null) return null;
        if (msgClass.equals(value.getClass().getName())) return value;
        if (value instanceof View || value instanceof CharSequence) return null;
        try {
            Class<?> c = value.getClass();
            while (c != null && c != Object.class) {
                for (Field f : c.getDeclaredFields()) {
                    Class<?> ft = f.getType();
                    if (ft.isPrimitive() || ft.isArray()) continue;
                    try {
                        f.setAccessible(true);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    Object nested = f.get(value);
                    if (nested == null) continue;
                    if (msgClass.equals(nested.getClass().getName())) return nested;
                    if (depth > 0) {
                        Object deeper = findMsg(nested, depth - 1);
                        if (deeper != null) return deeper;
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignored) {
            // 继续往下
        }
        return null;
    }

    private static Object msgFromAdapter(Object self, int pos) {
        if (self == null) return null;
        try {
            Method getItem = Silent.anyMethodDeep(self.getClass(), "getItem");
            if (getItem == null) return null;
            Object m = Silent.call(getItem, self, pos);
            if (m != null && m.getClass().getName().equals(msgClassName)) return m;
        } catch (Throwable ignored) {
            // 继续往下
        }
        return null;
    }

    /** 精确匹配 android.view.View，避免拿到 RecyclerView 之类的其它 View 字段。 */
    private static View rowOf(Object holder) {
        if (holder == null) return null;
        try {
            Field f = firstFieldOfType(holder.getClass(), View.class);
            if (f == null) return null;
            Object v = f.get(holder);
            return v instanceof View ? (View) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static volatile String msgClassName;

    /** 由 Features 在安装前调用：锚点解析一次，后面所有路径复用。 */
    static void prepare() {
        Class<?> msg = Anchors.cls(Anchors.MSG);
        msgClassName = msg == null ? S.WX_P2 : msg.getName();
        Class<?> adapter = Anchors.cls(Anchors.CHAT_ADAPTER);
        adapterName = adapter == null ? null : adapter.getName();
    }

    private AntiRecall() {}
}

package io.github.lex0m.lexin;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 行为降噪（v1.7.24）。
 *
 * 封号不是本地检测一件事。真正会被服务器判"异常客户端"的是**行为频率**：
 *   · 收到语音就立刻转文字（每条都转 ⇒ 语音识别请求量与正常用户差一个数量级）
 *   · 浏览图片就自动拉原图（一次浏览几十张 ⇒ CDN 请求形态不像人）
 *   · 批量给好友打标签（一分钟几十个 ⇒ 典型的营销号操作）
 * 这三件事在本模块里都是"开了就一直跑"的实现，长时间使用后曲线非常显眼。
 *
 * 这里给每个"会打到服务器"的动作加一道闸：最短间隔 + 每日上限 + 抖动。
 * 闸门是**默认开启**的（降噪不改功能语义，只是把节奏拉回人类区间）；
 * 「低风险模式」再把间隔拉长、上限压低，代价是慢一点。
 *
 * 本地功能（防撤回 / 去广告 / 美化 / 转发）一律不过闸 —— 它们不联网，降速只会让人烦。
 */
final class Safe {

    /** 低风险模式（面板可关；默认关，但降噪闸门永远生效）。 */
    static final String K_LOW_RISK = "low_risk";

    private static final class Slot {
        long last;
        int day;          // yyyyMMdd
        int count;

        boolean free(long now, long gap, int cap) {
            int today = dayOf(now);
            if (today != day) {
                day = today;
                count = 0;
            }
            if (count >= cap) return false;
            return now - last >= gap;
        }

        void use(long now) {
            last = now;
            count++;
        }

        private static int dayOf(long ms) {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTimeInMillis(ms);
            return c.get(java.util.Calendar.YEAR) * 10000
                    + (c.get(java.util.Calendar.MONTH) + 1) * 100
                    + c.get(java.util.Calendar.DAY_OF_MONTH);
        }
    }

    private static final Map<String, Slot> SLOTS = new ConcurrentHashMap<>();

    static boolean low() {
        try {
            return Storage.on(K_LOW_RISK, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 这一次能不能做。
     *
     * @param tag   动作名（voice / orig / batch…）
     * @param gapMs 正常模式的最短间隔
     * @param cap   正常模式的每日上限
     */
    static boolean allow(String tag, long gapMs, int cap) {
        try {
            if (tag == null) return true;
            long now = System.currentTimeMillis();
            boolean low = low();
            long gap = low ? gapMs * 3 : gapMs;
            int lim = low ? Math.max(1, cap / 3) : cap;
            // 抖动：固定节奏本身就是机器特征（±35%）
            long jitter = (long) (gap * (0.65 + Math.random() * 0.7));
            Slot s = SLOTS.get(tag);
            if (s == null) {
                synchronized (SLOTS) {
                    s = SLOTS.get(tag);
                    if (s == null) {
                        s = new Slot();
                        SLOTS.put(tag, s);
                    }
                }
            }
            synchronized (s) {
                if (!s.free(now, jitter, lim)) return false;
                s.use(now);
                return true;
            }
        } catch (Throwable t) {
            return true;      // 闸门自己出错不能把功能饿死
        }
    }

    /** 已用/上限（面板与诊断用）。 */
    static String report(String tag, long gapMs, int cap) {
        Slot s = SLOTS.get(tag);
        if (s == null) return "0/" + cap;
        synchronized (s) {
            int today = Slot.dayOf(System.currentTimeMillis());
            int used = s.day == today ? s.count : 0;
            return used + "/" + (low() ? Math.max(1, cap / 3) : cap);
        }
    }

    /** 人工重置（排查时用：面板不需要入口，诊断导出会带上）。 */
    static void reset() {
        SLOTS.clear();
    }

    private Safe() {}
}

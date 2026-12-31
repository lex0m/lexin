package io.github.lex0m.lexin;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 配置合并（v1.7.24，纯 Java，不依赖 Android —— 便于单元测试）。
 *
 * 背景：配置有**两份镜像**（模块私有目录的 .cfg、宿主侧 prefs 里的兜底），
 * 两边可能因为广播被拦 / 模块进程被冻结而短暂不一致。合并规则只有三条：
 *
 *   ① 版本号（{@link Storage#K_REV}）大的一方是权威；
 *   ② 版本号相同的旧全量里，本机**还没被确认**的写入（pending）优先；
 *   ③ pending 过期（默认 120 秒）后不再保护 —— 说明模块那边确实没收到，下一次全量说了算。
 *
 * 这三条写在一个纯函数里，是因为它出错的表现极其难查：
 * 「开关点开了，用一会儿又自己弹回去」「重启微信后恢复默认」。
 * 真机日志里这两件事和"广播丢了""模块没装""hook 没挂上"长得一模一样。
 */
final class CfgMerge {

    /**
     * 合并一份远端全量到本地镜像。
     *
     * @param mem        本地镜像（就地修改）
     * @param remote     远端全量（k → 编码后的值）
     * @param pendingVal 本地"刚写、未被确认"的值
     * @param pendingTs  本地 pending 的时间戳
     * @param now        当前时间（毫秒）
     * @param ttl        pending 保护期（毫秒）
     * @return 是否整份接受了远端（false = 远端比本地旧，只补了缺失键）
     */
    static boolean merge(Map<String, String> mem, Map<String, String> remote,
                         Map<String, String> pendingVal, Map<String, Long> pendingTs,
                         long now, long ttl) {
        if (mem == null || remote == null) return false;
        long localRev = rev(mem);
        long remoteRev = rev(remote);
        boolean accepted = remoteRev >= localRev;
        if (accepted) {
            mem.clear();
            mem.putAll(remote);
            ackPending(mem, pendingVal, pendingTs);
        } else {
            // 远端旧：只补本地没有的键，本地的新值一个都不许被覆盖
            for (Map.Entry<String, String> e : remote.entrySet()) {
                if (!mem.containsKey(e.getKey())) mem.put(e.getKey(), e.getValue());
            }
        }
        applyPending(mem, pendingVal, pendingTs, now, ttl);
        return accepted;
    }

    /** 把仍在保护期内的本地写入盖回镜像；过期的直接丢掉。 */
    static void applyPending(Map<String, String> mem, Map<String, String> pendingVal,
                             Map<String, Long> pendingTs, long now, long ttl) {
        if (pendingVal == null || pendingVal.isEmpty()) return;
        Iterator<Map.Entry<String, String>> it = pendingVal.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, String> e = it.next();
            Long ts = pendingTs == null ? null : pendingTs.get(e.getKey());
            if (ts == null || now - ts > ttl) {
                it.remove();
                if (pendingTs != null) pendingTs.remove(e.getKey());
                continue;
            }
            mem.put(e.getKey(), e.getValue());
        }
    }

    /** 远端值与本地 pending 相同 ⇒ 模块已经确认这条写入，撤锁。 */
    static void ackPending(Map<String, String> remote, Map<String, String> pendingVal,
                           Map<String, Long> pendingTs) {
        if (pendingVal == null || pendingVal.isEmpty() || remote == null) return;
        Iterator<Map.Entry<String, String>> it = pendingVal.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, String> e = it.next();
            String rv = remote.get(e.getKey());
            if (e.getValue() == null ? rv == null : e.getValue().equals(rv)) {
                it.remove();
                if (pendingTs != null) pendingTs.remove(e.getKey());
            }
        }
    }

    /** 从镜像里取出版本号（`l:` 或 `i:` 前缀都认）。 */
    static long rev(Map<String, String> mem) {
        if (mem == null) return 0L;
        String s = mem.get(Storage.K_REV);
        if (s == null || s.length() < 3) return 0L;
        char c = s.charAt(0);
        if (c != 'l' && c != 'i') return 0L;
        try {
            return Long.parseLong(s.substring(2));
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 测试/诊断用：把一份 k=v 行列表转成镜像。 */
    static Map<String, String> parse(java.util.List<String> kv) {
        Map<String, String> out = new HashMap<>();
        if (kv == null) return out;
        for (String line : kv) {
            int eq = line == null ? -1 : line.indexOf('=');
            if (eq <= 0) continue;
            out.put(line.substring(0, eq), line.substring(eq + 1));
        }
        return out;
    }

    private CfgMerge() {}
}

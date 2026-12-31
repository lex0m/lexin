package io.github.lex0m.lexin;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 运行时自适配：直接读宿主 APK 的 dex 字符串表，按槽位规则找候选类名。
 *
 * 为什么不用 ClassLoader 遍历：微信 7.8 万个类，逐个 loadClass 会触发静态初始化，
 * 副作用不可控。这里只读 dex 的字符串（类名在 dex 里本来就是明文），
 * 再用 Class.forName(name,false,loader) 做「不初始化」的指纹校验 —— 安全且够快。
 *
 * 一次扫描结果写入本机缓存（Anchors.learn），下次启动零成本；
 * 换微信版本时缓存 key 变化，自动重新扫。
 */
final class AutoScan {

    private static final String T = "svc-scan: ";

    private static final Map<String, List<String>> found = new ConcurrentHashMap<>();
    private static final Set<String> unresolved = ConcurrentHashMap.newKeySet();
    private static volatile boolean running = false;
    private static volatile boolean finished = false;
    private static volatile long startedAt = 0L;
    private static volatile Runnable onFinished;
    /**
     * 一次扫描的总时长上限（v1.7.27）。
     *
     * 纯 Java 逐 dex 抠字符串，在 286 MB / 十几个 classesN.dex 的包上，
     * 低端机可能跑到几十秒 —— 它跑在微信进程的后台线程里，会把 CPU 抢走（发热、掉帧）。
     * 到点就收工：已经找到的照样用，没找到的留给下次启动（结果已落学习缓存）。
     */
    private static final long MAX_SCAN_MS = 60_000L;
    private static volatile long deadline = 0L;

    /** 广播槽位没解析出来 —— 由 Anchors 在解析失败时调用。 */
    static void markUnresolved(String slot) {
        if (!finished) unresolved.add(slot);
    }

    /** 已经扫到的候选（没扫完就是空表）。 */
    static List<String> candidates(String slot) {
        List<String> l = found.get(slot);
        if (l != null) return l;
        return Collections.emptyList();
    }

    /** 有没有槽位还没解析出来 —— 决定要不要开扫描线程。 */
    static boolean needed() {
        return !unresolved.isEmpty() && !running && !finished;
    }

    /** 全自动适配的开关：有没解析出来的槽位就后台扫一遍。 */
    static void schedule() {
        if (finished || running || unresolved.isEmpty()) return;
        if (Features.app == null) return;
        synchronized (AutoScan.class) {
            if (finished || running) return;
            running = true;
            startedAt = System.currentTimeMillis();
            deadline = startedAt + MAX_SCAN_MS;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    scan();
                } catch (Throwable e) {
                    Log.d(T + "aborted: " + e.getClass().getSimpleName());
                } finally {
                    running = false;
                    finished = true;
                    Log.d(T + "done in " + (System.currentTimeMillis() - startedAt) + "ms");
                    Runnable cb = onFinished;
                    if (cb != null) {
                        try {
                            cb.run();
                        } catch (Throwable ignored) {
                            // 回调失败不影响扫描结果
                        }
                    }
                }
            }
        }, "s" + Integer.toHexString((int) (System.nanoTime() & 0xFFF)));
        t.setDaemon(true);
        t.start();
    }

    /** 扫描完成后回调（回到主线重试那些没装上的功能）。 */
    static void whenFinished(Runnable r) {
        if (finished) {
            try {
                r.run();
            } catch (Throwable ignored) {
                // 忽略
            }
            return;
        }
        onFinished = r;
    }

    static boolean isRunning() {
        return running;
    }

    /** 面板「重新适配」：清掉学习结果与本次扫描状态。 */
    static void reset() {
        synchronized (AutoScan.class) {
            found.clear();
            unresolved.clear();
            finished = false;
            onFinished = null;
        }
    }

    // ── 扫描本体 ─────────────────────────────────────────────────────────────

    private static void scan() throws Exception {
        String apk = Features.app.getApplicationInfo().sourceDir;
        Set<String> want = new HashSet<>();
        for (String slot : unresolved) {
            if (Anchors.rule(slot) == null) continue;   // 无规则 = 不可扫，别拖住 allDone
            want.add(slot);
        }
        if (want.isEmpty()) return;

        // 收集每个槽位的字节前缀（有稳定包名的槽位直接按前缀抠字符串）
        List<byte[]> prefixes = new ArrayList<>();
        List<String> prefixSlot = new ArrayList<>();
        List<String> broad = new ArrayList<>();
        // strings 特征槽位：解析 dex 方法体 const-string 定位（安卓17/新微信版本不在表里时的兼容兜底）
        List<String> stringSlots = new ArrayList<>();
        List<String[]> stringWanteds = new ArrayList<>();
        for (String slot : want) {
            JSONObject r = Anchors.rule(slot);
            if (r != null && !r.optBoolean("scan", true)
                    && r.optJSONArray("strings") == null) continue;   // 签名可能撞车，只认版本表（strings 特征除外）
            org.json.JSONArray stringsArr = r == null ? null : r.optJSONArray("strings");
            if (stringsArr != null && stringsArr.length() > 0) {
                // strings 特征槽位：解析 dex 方法体 const-string 定位（安卓17/新微信版本不在表里时的兼容兜底）
                String[] wanted = new String[stringsArr.length()];
                for (int i = 0; i < wanted.length; i++) wanted[i] = stringsArr.optString(i, "");
                stringSlots.add(slot);
                stringWanteds.add(wanted);
                continue;
            }
            String pkg = r == null ? "" : r.optString("pkg", "");
            boolean fingerprinted = r != null
                    && (!r.optString("method", "").isEmpty()
                    || !r.optString("fields", "").isEmpty());
            if (!pkg.isEmpty()) {
                prefixes.add(("L" + pkg.replace('.', '/') + "/").getBytes());
                prefixSlot.add(slot);
            } else if (fingerprinted) {
                broad.add(slot);
            }
        }
        if (prefixes.isEmpty() && broad.isEmpty() && stringSlots.isEmpty()) {
            Log.d(T + "nothing scannable");
            return;
        }

        ZipFile zip = null;
        try {
            zip = new ZipFile(apk);
            List<? extends ZipEntry> entries = Collections.list(zip.entries());
            Collections.sort(entries, new java.util.Comparator<ZipEntry>() {
                @Override
                public int compare(ZipEntry a, ZipEntry b) {
                    return a.getName().compareTo(b.getName());
                }
            });
            int dexCount = 0;
            for (ZipEntry e : entries) {
                String n = e.getName();
                if (!n.startsWith("classes") || !n.endsWith(".dex")) continue;
                dexCount++;
                byte[] data = read(zip, e);
                if (data == null) continue;
                if (System.currentTimeMillis() > deadline) {
                    Log.d(T + "deadline hit after " + dexCount + " dex, keep partial results");
                    break;
                }
                scanBytes(data, prefixes, prefixSlot, broad, stringSlots, stringWanteds, want);
                data = null;
            }
            // 微信用 Tinker 热修：运行时用的是补丁 dex，自动适配必须也扫它，
            // 否则"扫出来的类名"来自 base.apk，挂上去全是死类（2026-11-16 实测）。
            dexCount += scanTinkerPatches(prefixes, prefixSlot, broad, stringSlots, stringWanteds, want);
            Log.d(T + "dex=" + dexCount + " hits=" + found.size());
        } finally {
            close(zip);
        }
    }

    /** 候选里挑第一个通过指纹校验的，并写入学习缓存。 */
    /** 扫描一个 dex 字节块（base 与补丁 dex 共用）。 */
    private static void scanBytes(byte[] data, List<byte[]> prefixes, List<String> prefixSlot,
                                  List<String> broad, List<String> stringSlots,
                                  List<String[]> stringWanteds, Set<String> want) {
        for (int i = 0; i < prefixes.size(); i++) {
            String slot = prefixSlot.get(i);
            if (found.containsKey(slot)) continue;
            List<String> names = grab(data, prefixes.get(i), 24);
            if (names.isEmpty()) continue;
            pick(slot, names);
        }
        if (!broad.isEmpty()) {
            List<String> loose = grabLoose(data, 4000);
            for (String slot : broad) {
                if (found.containsKey(slot)) continue;
                pick(slot, loose);
            }
        }
        if (!stringSlots.isEmpty()) {
            for (int i = 0; i < stringSlots.size(); i++) {
                String slot = stringSlots.get(i);
                if (found.containsKey(slot)) continue;
                List<String> names = scanStrings(data, stringWanteds.get(i));
                if (names.isEmpty()) continue;
                learnStrings(slot, names);
            }
        }
    }

    /**
     * 扫描 Tinker 补丁 dex（{@code <dataDir>/tinker/patch-xxx/dex/tinker_classN.apk}）。
     *
     * 8.0.80 运行时用 `DelegateLastClassLoader` 从补丁 apk 加载类，base.apk 里的同名类是死类。
     * 只扫最新的一个补丁目录；返回扫过的 dex 数。
     */
    private static int scanTinkerPatches(List<byte[]> prefixes, List<String> prefixSlot,
                                         List<String> broad, List<String> stringSlots,
                                         List<String[]> stringWanteds, Set<String> want) {
        int n = 0;
        try {
            if (Features.app == null) return 0;
            java.io.File root = new java.io.File(Features.app.getDataDir(), "tinker");
            java.io.File[] patches = root.listFiles();
            if (patches == null || patches.length == 0) return 0;
            java.util.Arrays.sort(patches, new java.util.Comparator<java.io.File>() {
                @Override
                public int compare(java.io.File a, java.io.File b) {
                    long ta = a.lastModified(), tb = b.lastModified();
                    return ta == tb ? 0 : (ta < tb ? 1 : -1);
                }
            });
            for (java.io.File patch : patches) {
                java.io.File dexDir = new java.io.File(patch, "dex");
                java.io.File[] apks = dexDir.listFiles();
                if (apks == null) continue;
                for (java.io.File apk : apks) {
                    if (!apk.getName().endsWith(".apk") && !apk.getName().endsWith(".dex")) continue;
                    try {
                        if (apk.getName().endsWith(".dex")) {
                            byte[] data = readFile(apk);
                            if (data != null) {
                                scanBytes(data, prefixes, prefixSlot, broad, stringSlots,
                                        stringWanteds, want);
                                n++;
                            }
                        } else {
                            ZipFile z = new ZipFile(apk);
                            try {
                                for (ZipEntry e : Collections.list(z.entries())) {
                                    String nm = e.getName();
                                    if (!nm.startsWith("classes") || !nm.endsWith(".dex")) continue;
                                    byte[] data = read(z, e);
                                    if (data == null) continue;
                                    scanBytes(data, prefixes, prefixSlot, broad, stringSlots,
                                            stringWanteds, want);
                                    n++;
                                }
                            } finally {
                                close(z);
                            }
                        }
                    } catch (Throwable ignored) {
                        // 这个补丁文件坏了就跳过
                    }
                }
                break;      // 只扫最新补丁
            }
        } catch (Throwable t) {
            Log.d(T + "patch scan failed: " + t.getClass().getSimpleName());
        }
        return n;
    }

    private static byte[] readFile(java.io.File f) {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 32 * 1024 * 1024)];
            int off = 0, r;
            while (off < buf.length && (r = in.read(buf, off, buf.length - off)) > 0) off += r;
            return buf;
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }

    private static void pick(String slot, List<String> names) {
        for (String n : names) {
            try {
                Class<?> c = Class.forName(n, false, Features.loader);
                if (c == null) continue;
                if (!Anchors.fingerprintOk(slot, c)) continue;
                List<String> hit = new ArrayList<>(1);
                hit.add(n);
                found.put(slot, hit);
                Anchors.learn(slot, n);
                Log.d(T + "learned " + slot + " -> " + n);
                return;
            } catch (Throwable ignored) {
                // 下一个候选
            }
        }
    }

    /** 抠出匹配前缀的类描述符（去 L/;，点号分隔），去重、限量。 */
    private static List<String> grab(byte[] data, byte[] prefix, int limit) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int from = 0;
        while (out.size() < limit) {
            int at = indexOf(data, prefix, from);
            if (at < 0) break;
            from = at + 1;
            String raw = descriptorAt(data, at);
            if (raw == null || !seen.add(raw)) continue;
            out.add(raw);
        }
        return out;
    }

    /** 无包名锚点用的宽松扫描：只要形如 Lxx/yy; 的短名（微信的混淆类就长这样）。 */
    private static List<String> grabLoose(byte[] data, int limit) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 1; i < data.length - 4 && out.size() < limit; i++) {
            if (data[i] != 'L') continue;
            byte b1 = data[i + 1];
            if (b1 < 'a' || b1 > 'z') continue;
            String raw = descriptorAt(data, i);
            if (raw == null) continue;
            String[] seg = raw.split("\\.");
            if (seg.length != 2) continue;
            if (seg[0].length() < 2 || seg[0].length() > 4) continue;
            if (seg[1].length() < 1 || seg[1].length() > 4) continue;
            if (!seg[0].matches("[a-z0-9]+") || !seg[1].matches("[a-z0-9_]+")) continue;
            if (seen.add(raw)) out.add(raw);
            i += raw.length();          // 跳过这一个，别在同一个串里反复匹配
        }
        return out;
    }

    /**
     * 从 at 处的 'L' 读一个类描述符，返回 **Class.forName 认的类名**（点号分隔、去掉开头的 L）。
     * 早期版本直接返回了 dex 里的 `Lcom/foo/bar;` 原样字符串，导致候选类名全部 ClassNotFound，
     * 第四级"运行时扫描"实际上从来没生效过。
     */
    private static String descriptorAt(byte[] data, int at) {
        StringBuilder sb = new StringBuilder(40);
        for (int i = at + 1, n = 0; i < data.length && n < 160; i++, n++) {
            byte b = data[i];
            if (b == ';') {
                return sb.length() > 2 ? sb.toString() : null;
            }
            if (b == '/') {
                sb.append('.');
                continue;
            }
            if (b == '$' || b == '_' || b == '.' || b == '-') {
                sb.append((char) b);
                continue;
            }
            if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9')) {
                sb.append((char) b);
                continue;
            }
            return null;
        }
        return null;
    }

    private static int indexOf(byte[] hay, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /** 直接采纳 strings 扫描命中的类名（类级字符串特征已在校验里），写入缓存。 */
    private static void learnStrings(String slot, List<String> names) {
        for (String n : names) {
            try {
                Class<?> c = Class.forName(n, false, Features.loader);
                if (c == null) continue;
                List<String> hit = new ArrayList<>(1);
                hit.add(n);
                found.put(slot, hit);
                Anchors.learn(slot, n);
                Log.d(T + "learned(strings) " + slot + " -> " + n);
                return;
            } catch (Throwable ignored) {
                // 下一个
            }
        }
    }

    /** 在单个 dex 里，找「类里所有方法引用的字符串并集包含全部 wanted」的候选类名。 */
    private static List<String> scanStrings(byte[] d, String[] wanted) {
        List<String> out = new ArrayList<>();
        try {
            int nString = u4(d, 0x38), oString = u4(d, 0x3C);
            int nType = u4(d, 0x40), oType = u4(d, 0x44);
            int nMethod = u4(d, 0x58), oMethod = u4(d, 0x5C);
            int nClass = u4(d, 0x60), oClass = u4(d, 0x64);
            for (int k = 0; k < nClass && out.size() < 4; k++) {
                int base = oClass + k * 32;
                int clsIdx = u4(d, base);
                String clsName = typeName(d, oType, nType, oString, clsIdx);
                if (clsName == null) continue;
                int dataOff = u4(d, base + 24);
                if (dataOff == 0) continue;
                java.util.Set<String> allStr = new java.util.HashSet<>();
                int[] p = {dataOff};
                int sf = uleb(d, p), inf = uleb(d, p), dm = uleb(d, p), vm = uleb(d, p);
                int idx = 0;
                for (int i = 0; i < sf + inf; i++) {
                    idx += uleb(d, p);
                    uleb(d, p);
                }
                idx = 0;
                for (int i = 0; i < dm + vm; i++) {
                    int diff = uleb(d, p);
                    uleb(d, p);
                    int codeOff = uleb(d, p);
                    idx = step(idx, diff, nMethod);
                    if (codeOff == 0) continue;
                    collectConstStrings(d, codeOff, nString, oString, allStr);
                }
                boolean hit = true;
                for (String w : wanted) {
                    if (w == null || w.isEmpty()) continue;
                    boolean found = false;
                    for (String s : allStr) {
                        if (s.contains(w)) {
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        hit = false;
                        break;
                    }
                }
                if (hit) out.add(clsName);
            }
        } catch (Throwable ignored) {
            // 解析失败就当没有
        }
        return out;
    }

    /** 收集一个方法里所有 const-string / const-string/jumbo 引用的字符串。 */
    private static void collectConstStrings(byte[] d, int codeOff, int nString, int oString,
                                            java.util.Set<String> out) {
        try {
            if (codeOff <= 0 || codeOff + 16 > d.length) return;
            int insnsSize = u4(d, codeOff + 12);
            int base = codeOff + 16;
            for (int i = 0; i < insnsSize; i++) {
                int off = base + i * 2;
                if (off + 6 > d.length) break;
                int u = u2(d, off);
                int op = u & 0xFF;
                if (op == 0x1A) {
                    int idx = u2(d, off + 2);
                    if (idx < nString) {
                        String s = strAt(d, oString, idx);
                        if (s != null) out.add(s);
                    }
                } else if (op == 0x1B) {
                    int idx = u4(d, off + 2);
                    if (idx < nString) {
                        String s = strAt(d, oString, idx);
                        if (s != null) out.add(s);
                    }
                }
            }
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    private static String typeName(byte[] d, int oType, int nType, int oString, int typeIdx) {
        if (typeIdx < 0 || typeIdx >= nType) return null;
        int tbase = oType + typeIdx * 4;
        int strIdx = u4(d, tbase);
        String desc = strAt(d, oString, strIdx);
        if (desc == null) return null;
        if (desc.startsWith("L") && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1).replace('/', '.');
        }
        return null;
    }

    private static String strAt(byte[] d, int oString, int i) {
        if (i < 0) return null;
        int off = u4(d, oString + i * 4);
        int[] p = {off};
        uleb(d, p);
        int s = p[0];
        int e = s;
        while (e < d.length && d[e] != 0) e++;
        if (e > d.length) return null;
        try {
            return new String(d, s, e - s, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private static int uleb(byte[] d, int[] p) {
        int r = 0, shift = 0;
        while (p[0] < d.length) {
            int b = d[p[0]++] & 0xFF;
            r |= (b & 0x7F) << shift;
            shift += 7;
            if ((b & 0x80) == 0) break;
        }
        return r;
    }

    private static int step(int prev, int diff, int limit) {
        int nxt = prev + diff;
        if (nxt >= limit) nxt = diff < limit ? diff : nxt;
        return nxt;
    }

    private static int u2(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8);
    }

    private static int u4(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8)
                | ((d[off + 2] & 0xFF) << 16) | ((d[off + 3] & 0xFF) << 24);
    }

    private static byte[] read(ZipFile zip, ZipEntry e) {
        InputStream in = null;
        try {
            long size = e.getSize();
            if (size <= 0 || size > 64L * 1024 * 1024) return null;
            in = zip.getInputStream(e);
            byte[] buf = new byte[(int) size];
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r <= 0) break;
                off += r;
            }
            return off == buf.length ? buf : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
                // 忽略
            }
        }
    }

    private static void close(ZipFile z) {
        try {
            if (z != null) z.close();
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    private AutoScan() {}
}

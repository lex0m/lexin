"""Runs the real CfgMerge Java code: the rule that decides who wins between the
two config mirrors (module .cfg vs host fallback prefs).

这是 v1.7.24 修的那条「改了开关、用一会儿自己弹回去 / 重启微信回默认」的核心判定。
纯 Java（无 Android 依赖），所以可以真跑，不是读源码猜。
"""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

PROJECT = Path(__file__).resolve().parents[1]
PKG = 'io.github.lex0m.lexin'
REL = Path('src/io/github/lex0m/lexin/CfgMerge.java')
STORAGE_REL = Path('src/io/github/lex0m/lexin/Storage.java')

STUBS = {
    # CfgMerge 只依赖 Storage.K_REV（版本号键名）；这里给一个替身，顺便锁住"键名不能随便改"
    PKG + '.Storage': '''class Storage {
       static final String K_REV = "_r";
    }''',
    PKG + '.CfgMergeTestMain': '''public class CfgMergeTestMain {
       static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

       static java.util.Map<String,String> map(String... kv) {
           java.util.Map<String,String> m = new java.util.LinkedHashMap<>();
           for (String line : kv) {
               int eq = line.indexOf('=');
               m.put(line.substring(0, eq), line.substring(eq + 1));
           }
           return m;
       }

       public static void main(String[] unused) {
           long now = 1_000_000L;
           long ttl = 120_000L;

           // ① 远端版本更新：整份接收
           java.util.Map<String,String> mem = map("_r=l:100", "ads=b:0");
           java.util.Map<String,String> remote = map("_r=l:200", "ads=b:1");
           boolean accepted = CfgMerge.merge(mem, remote, new java.util.HashMap<>(), new java.util.HashMap<>(), now, ttl);
           check(accepted, "newer remote must be accepted wholesale");
           check("b:1".equals(mem.get("ads")), "remote value must land");

           // ② 远端版本更旧：本地新值不许被冲掉，缺失键补齐
           mem = map("_r=l:900", "ads=b:1");
           remote = map("_r=l:800", "ads=b:0", "media=b:1");
           accepted = CfgMerge.merge(mem, remote, new java.util.HashMap<>(), new java.util.HashMap<>(), now, ttl);
           check(!accepted, "older remote must not be accepted wholesale");
           check("b:1".equals(mem.get("ads")), "local newer value must survive a stale full push");
           check("b:1".equals(mem.get("media")), "missing key from remote should be filled");

           // ③ 保护期内的 pending：即使远端版本更新，也必须盖回本地写入
           mem = map("_r=l:100", "ads=b:0");
           java.util.Map<String,String> pend = map("ads=b:1");
           java.util.Map<String,Long> ts = new java.util.HashMap<>();
           ts.put("ads", now - 10_000L);
           remote = map("_r=l:500", "ads=b:0");
           CfgMerge.merge(mem, remote, pend, ts, now, ttl);
           check("b:1".equals(mem.get("ads")), "pending local write must win inside TTL");

           // ④ pending 过期：不再保护（说明模块确实没收到，下一次全量说了算）
           mem = map("_r=l:100", "ads=b:0");
           pend = map("ads=b:1");
           ts = new java.util.HashMap<>();
           ts.put("ads", now - ttl - 1L);
           remote = map("_r=l:500", "ads=b:0");
           CfgMerge.merge(mem, remote, pend, ts, now, ttl);
           check("b:0".equals(mem.get("ads")), "expired pending must be dropped");
           check(pend.isEmpty(), "expired pending entry must be removed");

           // ⑤ 远端确认了 pending：撤锁（之后的全量不再被它盖住）
           mem = map("_r=l:100", "ads=b:1");
           pend = map("ads=b:1");
           ts = new java.util.HashMap<>();
           ts.put("ads", now - 1000L);
           remote = map("_r=l:600", "ads=b:1");
           CfgMerge.merge(mem, remote, pend, ts, now, ttl);
           check(pend.isEmpty(), "acked pending must be released");

           // ⑥ 版本号解析：l: 与 i: 都认，坏值一律当 0
           check(CfgMerge.rev(map("_r=l:123")) == 123L, "l: parsing");
           check(CfgMerge.rev(map("_r=i:77")) == 77L, "i: parsing");
           check(CfgMerge.rev(map("_r=xxx")) == 0L, "garbage rev must be 0");
           check(CfgMerge.rev(map()) == 0L, "missing rev must be 0");

           // ⑦ 两边都没有版本号（老配置）：远端按"更新"处理，避免永远不接收
           mem = map("ads=b:0");
           remote = map("ads=b:1");
           accepted = CfgMerge.merge(mem, remote, new java.util.HashMap<>(), new java.util.HashMap<>(), now, ttl);
           check(accepted && "b:1".equals(mem.get("ads")), "no-rev mirrors should accept remote");
       }
    }''',
}


class CfgMergeTests(unittest.TestCase):
    def test_merge_rules(self):
        with tempfile.TemporaryDirectory(prefix='lexin cfgmerge ') as d:
            root = Path(d)
            files = []
            for qname, body in STUBS.items():
                f = root.joinpath(*qname.split('.')).with_suffix('.java')
                f.parent.mkdir(exist_ok=True, parents=True)
                f.write_text('package ' + qname.rsplit('.', 1)[0] + ';\n' + body, encoding='utf-8')
                files.append(str(f))
            source = Path(os.environ.get('CFGMERGE_SOURCE_OVERRIDE', PROJECT / REL))
            out = root / 'classes'
            out.mkdir()
            for cmd in (['javac', '--release', '11', '-encoding', 'UTF-8', '-d', str(out), str(source), *files],
                        ['java', '-cp', str(out), PKG + '.CfgMergeTestMain']):
                run = subprocess.run(cmd, text=True, capture_output=True, timeout=60)
                self.assertEqual(run.returncode, 0, run.stdout + run.stderr)

    def test_storage_uses_the_merge_and_keeps_rev_key(self):
        """契约测试：Storage 必须走 CfgMerge，并且版本号键名与 CfgMerge 的约定一致。"""
        storage = (PROJECT / STORAGE_REL).read_text(encoding='utf-8')
        self.assertIn('CfgMerge.merge(mem, remote, pendingVal, pendingTs', storage)
        self.assertIn('static final String K_REV = "_r";', storage)
        self.assertIn('CfgMerge.applyPending(', storage)


if __name__ == '__main__':
    unittest.main(verbosity=2)

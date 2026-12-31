"""Runs the actual Holo.apply Java code with stand-ins for Android windows/hooks."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

PROJECT = Path(__file__).resolve().parents[1]
PKG = 'io.github.lex0m.lexin'
REL = Path('src/io/github/lex0m/lexin/Holo.java')
STUBS = {
    'android.app.Activity': 'public class Activity { public android.view.Window getWindow() { return null; } }',
    'android.graphics.Color': 'public class Color { public static final int TRANSPARENT=0; }',
    'android.graphics.PixelFormat': 'public class PixelFormat { public static final int TRANSLUCENT=-3; }',
    'android.graphics.drawable.Drawable': 'public class Drawable {}',
    'android.graphics.drawable.ColorDrawable': 'public class ColorDrawable extends Drawable { public ColorDrawable(int value) {} }',
    'android.view.WindowManager': '''public interface WindowManager {
       public class LayoutParams { public static final int FLAG_SHOW_WALLPAPER=16;
           public int format=42, flags=64; public float alpha=1f; }
    }''',
    'android.view.Window': '''public class Window {
       public WindowManager.LayoutParams args=new WindowManager.LayoutParams();
       public int writes=0, backgrounds=0;
       public class Decor {
           android.graphics.drawable.Drawable bg = new android.graphics.drawable.ColorDrawable(0x123456);
           public android.graphics.drawable.Drawable getBackground() { return bg; }
       }
       Decor decor = new Decor();
       public WindowManager.LayoutParams getAttributes() { return args; }
       public void setAttributes(WindowManager.LayoutParams next) { args=next; writes++; }
       public void setBackgroundDrawable(android.graphics.drawable.Drawable bg) { backgrounds++; }
       public Decor getDecorView() { return decor; }
    }''',
    'de.robv.android.xposed.XC_MethodHook': '''public class XC_MethodHook {
       public static class MethodHookParam { public Object thisObject; public Object[] args; }
       protected void afterHookedMethod(MethodHookParam p) {}
    }''',
    'de.robv.android.xposed.XposedBridge': '''public class XposedBridge {
       public static void hookAllMethods(Class<?> c, String name, XC_MethodHook hook) {}
    }''',
    'de.robv.android.xposed.XposedHelpers': '''public class XposedHelpers {
       public static Object getObjectField(Object o, String k) { return null; }
    }''',
    'android.os.Build': 'public class Build { public static class VERSION { public static final int SDK_INT=35; } }',
    PKG + '.Storage': '''class Storage {
       static boolean enabled=false; static int pct=70;
       static boolean on(String k, boolean fallback) { return enabled; }
       static int num(String k, int fallback) { return pct; }
    }''',
    PKG + '.Beautify': 'class Beautify { static void refresh(Object view) {} }',
    PKG + '.Log': 'class Log { static void d(String message) {} }',
    PKG + '.Status': '''class Status {
       static void set(String name, boolean ok) {}
       static void armed(String name, int count) {}
       static void note(String name, String message) {}
    }''',
    PKG + '.HoloTestMain': '''public class HoloTestMain {
       static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
       public static void main(String[] unused) throws Exception {
           java.lang.reflect.Method apply=Holo.class.getDeclaredMethod("apply",android.view.Window.class);
           apply.setAccessible(true);
           android.view.Window w=new android.view.Window();
           apply.invoke(null,w);
           check(w.writes==0, "disabled must not touch fresh window");
           Storage.enabled=true;
           apply.invoke(null,w);
           check(w.writes==1 && w.backgrounds==1 && w.args.alpha==.7f && w.args.format==-3,
                 "first enable applies once");
           apply.invoke(null,w);
           check(w.writes==1, "same setting must not rewrite");
           w.args.flags|=256;
           Storage.pct=90;
           apply.invoke(null,w);
           check(w.args.alpha==.9f && w.writes==2, "changed setting did not update existing window");
           check(w.backgrounds==1 && w.args.format==-3 && (w.args.flags&256)!=0,
                 "percent change should not reset background, format, or host flags");
           apply.invoke(null,w);
           check(w.writes==2, "repeated resume should not rewrite");
           android.view.Window fresh=new android.view.Window();
           apply.invoke(null,fresh);
           check(fresh.args.alpha==.9f && fresh.writes==1, "new window uses current setting");
           Storage.pct=1; apply.invoke(null,w);
           check(w.args.alpha==.4f, "out-of-range should clamp");
           Storage.enabled=false; apply.invoke(null,w);
           check(w.args.alpha==1f, "disable restores opacity");
           check(w.args.format==42, "disable restores original pixel format");
           check(w.backgrounds==2, "disable restores original background drawable");
           int writes=w.writes;
           apply.invoke(null,w);
           check(w.writes==writes, "repeated disable does not rewrite");
           Storage.enabled=true; Storage.pct=80; apply.invoke(null,w);
           check(w.args.alpha==.8f && w.writes==writes+1, "re-enable reapplies current setting");
       }
    }''',
}


class HoloTests(unittest.TestCase):
    def test_window_lifecycle(self):
        with tempfile.TemporaryDirectory(prefix='lexin holo ') as d:
            root = Path(d)
            files = []
            for qname, body in STUBS.items():
                f = root.joinpath(*qname.split('.')).with_suffix('.java')
                f.parent.mkdir(exist_ok=True, parents=True)
                f.write_text('package ' + qname.rsplit('.', 1)[0] + ';\n' + body, encoding='utf-8')
                files.append(str(f))
            source = Path(os.environ.get('HOLO_SOURCE_OVERRIDE', PROJECT / REL))
            out = root / 'classes'
            out.mkdir()
            for cmd in (['javac', '--release', '11', '-encoding', 'UTF-8', '-d', str(out), str(source), *files],
                        ['java', '-cp', str(out), PKG + '.HoloTestMain']):
                run = subprocess.run(cmd, text=True, capture_output=True, timeout=45)
                self.assertEqual(run.returncode, 0, run.stdout + run.stderr)


if __name__ == '__main__':
    unittest.main(verbosity=2)

"""Exercises the real Env compatibility layer against Android stand-ins.

Covers API 28-36, ROM families, ABI width, multi-user, dark/compact UI and
framework capability probes. It asserts *policy decisions*, not just strings,
so that "auto adaptation" cannot silently become documentation.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

PROJECT = Path(__file__).resolve().parents[1]
PKG = 'io.github.lex0m.lexin'

STUBS = {
'android.os.Build': '''public class Build {
 public static String DISPLAY="fixture",MANUFACTURER="fixture",BRAND="fixture",MODEL="fixture",CPU_ABI="arm64-v8a";
 public static String[] SUPPORTED_ABIS={"arm64-v8a"}, SUPPORTED_64_BIT_ABIS={"arm64-v8a"};
 public static class VERSION { public static int SDK_INT=35; public static String RELEASE="15", INCREMENTAL="fixture"; }
}''',
'android.os.Process': '''public class Process {
 public static boolean SIXTY_FOUR=true; public static int UID=10123;
 public static boolean is64Bit(){return SIXTY_FOUR;}
 public static int myPid(){return 4242;}
 public static int myUid(){return UID;}
}''',
'android.os.Environment': '''public class Environment {
 public static boolean ALL_FILES=false;
 public static boolean isExternalStorageManager(){return ALL_FILES;}
}''',
'android.content.res.Configuration': '''public class Configuration {
 public static final int UI_MODE_NIGHT_MASK=0x30, UI_MODE_NIGHT_YES=0x20, UI_MODE_NIGHT_NO=0x10;
 public int uiMode=UI_MODE_NIGHT_NO, screenWidthDp=411, screenHeightDp=891;
}''',
'android.content.res.Resources': '''public class Resources {
 public final Configuration cf=new Configuration();
 public Configuration getConfiguration(){return cf;}
}''',
'android.content.pm.PackageManager': '''public class PackageManager {
 public static final int PERMISSION_GRANTED=0, PERMISSION_DENIED=-1;
}''',
'android.content.Context': '''public class Context {
 public static final String PKG_NAME="com.tencent.mm";
 public String pkg=PKG_NAME; public int notif=0, write=0;
 public final android.content.res.Resources res=new android.content.res.Resources();
 public android.content.res.Resources getResources(){return res;}
 public String getPackageName(){return pkg;}
 public java.io.File getDataDir(){return new java.io.File("fixture-data");}
 public int checkSelfPermission(String name){
  return name!=null && name.contains("WRITE_EXTERNAL") ? write : notif;
 }
}''',
'de.robv.android.xposed.XC_MethodHook': 'public abstract class XC_MethodHook {}',
'de.robv.android.xposed.XposedBridge': '''public class XposedBridge {
 public static int VERSION=82; public static String VARIANT="";
 public static int getXposedVersion(){return VERSION;}
 public static String getXposedVariant(){return VARIANT;}
 public static Object hookMethod(java.lang.reflect.Member m,XC_MethodHook c){return null;}
 public static java.util.Set<Object> hookAllMethods(Class<?> c,String n,XC_MethodHook h){return null;}
 public static Object invokeOriginalMethod(java.lang.reflect.Member m,Object o,Object[] a){return null;}
}''',
'de.robv.android.xposed.XSharedPreferences': '''public class XSharedPreferences {
 public XSharedPreferences(String pkg,String name){}
 public void reload(){} public String getString(String k,String d){return d;}
}''',
PKG+'.Compat': '''class Compat {
 static String ROM="AOSP", NAME="Android 15";
 static boolean ROOTLESS=false, INSTALLED=true;
 static String rom(){return ROM;}
 static String sdkName(){return NAME;}
 static boolean isRootless(){return ROOTLESS;}
 static boolean moduleInstalled(){return INSTALLED;}
 static boolean is64Bit(){return android.os.Process.is64Bit();}
}''',
PKG+'.Entry': 'class Entry {static final String HOST="com.tencent.mm";}',
PKG+'.Veil': 'class Veil {static final String HOST="com.tencent.mm"; static final String PKG="io.github.lex0m.lexin";}',
PKG+'.Features': 'class Features {static ClassLoader loader=null;}',
PKG+'.Log': 'class Log {static void d(String s){} static void a(String s){}}',
PKG+'.WxVersion': 'class WxVersion {static String label(){return "8.0.80 (3220)";}}',
PKG+'.Anchors': '''class Anchors {
 static boolean covered=true; static int learnedN=0;
 static boolean tableCovered(){return covered;}
 static int learnedCount(){return learnedN;}
}''',
PKG+'.DexFind': '''class DexFind {
 static String STATUS="";
 static String status(){return STATUS;}
}''',
PKG+'.EnvMain': '''public class EnvMain {
 static void ok(boolean v,String why){if(!v)throw new AssertionError(why);}
 static boolean has(java.util.List<String> l,String part){
  for(String s:l) if(s!=null && s.contains(part)) return true; return false;
 }
 static void boot(int sdk,String rom,boolean is64,int uid){
  android.os.Build.VERSION.SDK_INT=sdk;
  android.os.Build.VERSION.RELEASE=String.valueOf(sdk-21);
  Compat.ROM=rom;
  android.os.Process.SIXTY_FOUR=is64;
  android.os.Process.UID=uid;
  Env.invalidate();
 }
 public static void main(String[] a){
  android.content.Context c=new android.content.Context();
  // 1) Android 15 + HyperOS + 64 位：前台服务配额、厂商拦截、重试次数
  boot(35,"MIUI/HyperOS",true,10123);
  Env.init(c);
  ok(Env.fgsQuota(),"API35 must report dataSync quota");
  ok(Env.broadcastHostile(),"MIUI/HyperOS must be treated as broadcast-hostile");
  ok(Env.channelRetries()==6,"hostile ROM needs more retries, got "+Env.channelRetries());
  ok(Env.backgroundLaunchRestricted(),"API35 must know BAL restrictions");
  ok(!Env.compactUi(),"411dp is not compact");
  ok(has(Env.tips(),"6 小时"),"quota tip missing");
  ok(Env.summary().contains("35"),"summary missing api");
  ok(Env.report().contains("微信 8.0.80"),"report missing host version");

  // 2) Android 9 + AOSP + 小屏：不应有 35 的限制，紧凑版式生效
  boot(28,"AOSP",true,10123);
  c.res.cf.screenWidthDp=320; c.res.cf.screenHeightDp=560;
  c.pkg="io.github.lex0m.lexin";  // 存储权限属于模块 App，必须在模块进程里判
  c.write=-1;                     // API28 未授予 WRITE_EXTERNAL_STORAGE
  Env.init(c);
  ok(!Env.fgsQuota(),"API28 must not claim quota");
  ok(!Env.backgroundLaunchRestricted(),"API28 has no BAL restriction");
  ok(!Env.broadcastHostile(),"AOSP must not be treated as hostile");
  ok(Env.channelRetries()==3,"AOSP retries");
  ok(Env.compactUi(),"320dp must be compact");
  ok(has(Env.tips(),"存储权限"),"API28 storage tip missing");

  // 3) 32 位微信进程：native 不可用，必须明确说出来
  c.write=0; c.pkg="com.tencent.mm";
  boot(33,"AOSP",false,10123);
  Env.init(c);
  ok(!Env.nativeUsable(),"32-bit must not be native-usable");
  ok(has(Env.tips(),"32 位"),"32-bit tip missing");

  // 4) 多用户 / 分身：user 999
  boot(34,"ColorOS",true,99900123);
  Env.init(c);
  ok(Env.secondaryUser(),"secondary user not detected");
  ok(has(Env.tips(),"分身"),"secondary-user tip missing");
  ok(Env.channelRetries()==6,"ColorOS is hostile too");

  // 5) 存储三档：29 没有 all-files 开关；30+ 看 isExternalStorageManager
  android.os.Environment.ALL_FILES=true;
  c.pkg="io.github.lex0m.lexin";
  boot(29,"AOSP",true,10123); Env.init(c);
  ok(!Env.allFiles(),"API29 must never claim mailbox access");
  boot(30,"AOSP",true,10123); Env.init(c);
  ok(Env.allFiles(),"API30 should follow isExternalStorageManager");
  ok(Env.allFilesKnown(),"module process must know its own storage state");
  android.os.Environment.ALL_FILES=false;
  Env.invalidate(); Env.init(c);
  ok(!Env.allFiles(),"API30 without permission must be false");
  ok(has(Env.tips(),"所有文件访问"),"all-files tip missing");
  android.os.Environment.ALL_FILES=true;

  // 6) 深色 + 框架能力
  c.pkg="com.tencent.mm";
  boot(35,"AOSP",true,10123);
  c.res.cf.uiMode=android.content.res.Configuration.UI_MODE_NIGHT_YES;
  c.res.cf.screenWidthDp=411;
  de.robv.android.xposed.XposedBridge.VARIANT="LSPosed";
  Env.init(c);
  ok(Env.night(),"night mode not detected");
  ok(Env.report().contains("深色"),"report missing dark");
  ok(Env.framework().equals("LSPosed"),"variant not used");
  ok(Env.capHookAll(),"hookMethod capability missing on api-82 shape");
  ok(Env.capInvokeOriginal(),"invokeOriginalMethod capability missing");
  ok(Env.capSharedPrefs(),"XSharedPreferences presence missing");
  ok(!Env.allFilesKnown(),"host process must not claim module storage state");
  ok(Env.tips().toString().contains("所有文件访问"),"host-side storage tip missing");
  de.robv.android.xposed.XposedBridge.VARIANT="";
  de.robv.android.xposed.XposedBridge.VERSION=93;
  Env.invalidate(); Env.init(c);
  ok(Env.framework().equals("LSPosed"),"api>=93 should read as LSPosed");

  // 7) 模块进程里不该说"未装框架"（它在宿主进程才看得见）
  c.pkg="io.github.lex0m.lexin";
  Env.invalidate(); Env.init(c);
  ok(Env.report().contains("模块进程"),"module-process report missing");
  ok(!Env.report().contains("未装框架"),"module process must not claim no framework");

  // 8) 内嵌形态：组件不存在时给出可用性提示
  Compat.ROOTLESS=true; Compat.INSTALLED=false;
  c.pkg="com.tencent.mm";
  Env.invalidate(); Env.init(c);
  ok(Env.embedded(),"embedded form not reported");
  ok(!Env.moduleInstalled(),"missing module app not reported");
  ok(has(Env.tips(),"模块 App 未装"),"missing-app tip absent");
 }
}'''
}


class EnvTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='lexin env ')
        cls.root = Path(cls.tmp.name)
        files = []
        for qname, body in STUBS.items():
            f = cls.root.joinpath(*qname.split('.')).with_suffix('.java')
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text('package ' + qname.rsplit('.', 1)[0] + ';\n' + body)
            files.append(str(f))
        files.append(str(PROJECT / 'src/io/github/lex0m/lexin/Env.java'))
        cls.classes = cls.root / 'classes'
        cls.classes.mkdir()
        run = subprocess.run(['javac', '--release', '11', '-encoding', 'UTF-8',
                              '-d', str(cls.classes), *files],
                             text=True, capture_output=True, timeout=90)
        if run.returncode:
            cls.tmp.cleanup()
            raise AssertionError(run.stdout + run.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_policy_matrix(self):
        run = subprocess.run(['java', '-cp', str(self.classes), PKG + '.EnvMain'],
                             text=True, capture_output=True, timeout=60)
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)


if __name__ == '__main__':
    unittest.main(verbosity=2)

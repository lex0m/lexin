"""Execute actual metadata, framework and service classes against Android stand-ins.
No claim about ART/OEM service policy: those require device tests.
"""
from pathlib import Path
import os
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
 public static final int PERMISSION_GRANTED=0;
 public static boolean is64Bit(){return true;}
 public static int myPid(){return 4242;}
 public static int myUid(){return 10000;}
}''',
'android.os.IBinder': 'public interface IBinder {}',
'android.content.pm.ApplicationInfo': '''public class ApplicationInfo {
 public String sourceDir; public String[] splitSourceDirs; public int targetSdkVersion=35;
}''',
'android.content.pm.PackageInfo': '''public class PackageInfo {
 public String versionName; public int versionCode; public long longCode;
 public long getLongVersionCode(){ return longCode; }
}''',
'android.content.pm.PackageManager': '''public class PackageManager {
 public static final int PERMISSION_GRANTED=0;
 public int failures, calls; public boolean visible=true;
 public PackageInfo info=new PackageInfo(); public ApplicationInfo ai=new ApplicationInfo();
 public PackageInfo getPackageInfo(String name,int flags) {
  calls++; if(failures>0){failures--;throw new IllegalStateException("not ready");} return info;
 }
 public ApplicationInfo getApplicationInfo(String name,int flags) {
  if (!visible) throw new IllegalStateException("not visible"); return ai;
 }
}''',
'android.content.Intent': '''public class Intent {
 public static final String ACTION_BOOT_COMPLETED="android.intent.action.BOOT_COMPLETED";
 String action;
 public Intent(){} public Intent(Context c,Class<?> cls){} public Intent(String a){action=a;}
 public String getAction(){return action;}
}''',
'android.content.Context': '''public class Context {
 public static final String NOTIFICATION_SERVICE="notification";
 public android.content.pm.PackageManager pm=new android.content.pm.PackageManager();
 public int starts; public boolean rejectStart;
 public android.content.pm.PackageManager getPackageManager(){return pm;}
  public android.content.ContentResolver getContentResolver(){return new android.content.ContentResolver();}
  public android.content.pm.ApplicationInfo getApplicationInfo(){return pm.ai;}
 public Object getSystemService(String name){return new android.app.NotificationManager();}
 public void startForegroundService(Intent i){if(rejectStart)throw new IllegalStateException("restricted");starts++;}
 public int checkSelfPermission(String p){return 0;}
}''',
'android.content.ContentResolver': '''public class ContentResolver {
  public android.os.Bundle call(android.net.Uri u,String m,String a,android.os.Bundle e){return null;}
}''',
'android.net.Uri': '''public class Uri {
  public static Uri parse(String s){return new Uri();}
}''',
'android.os.Bundle': '''public class Bundle {
  public boolean ok;
  public boolean getBoolean(String k,boolean d){return ok;}
}''',
'android.content.BroadcastReceiver': 'public abstract class BroadcastReceiver { public abstract void onReceive(Context c,Intent i); }',
'android.app.NotificationChannel': '''public class NotificationChannel {
 public NotificationChannel(String a,String b,int c){} public void setDescription(String a){}
}''',
'android.app.NotificationManager': '''public class NotificationManager {
 public static final int IMPORTANCE_MIN=1;
 public void createNotificationChannel(NotificationChannel c){}
}''',
'android.app.Notification': '''public class Notification {
 public static class Builder {
 public Builder(android.content.Context c,String channel){}
 public Builder setContentTitle(String v){return this;} public Builder setContentText(String v){return this;}
 public Builder setSmallIcon(int v){return this;} public Builder setOngoing(boolean v){return this;}
 public Notification build(){return new Notification();}
 }
}''',
'android.app.Service': '''public class Service extends android.content.Context {
 public static final int STOP_FOREGROUND_REMOVE=1,START_NOT_STICKY=2,START_STICKY=1;
 public int stopped,removed,twoArg,threeArg; public boolean rejectForeground, rejectRemove;
 public void onCreate(){} public void onDestroy(){}
 public int onStartCommand(android.content.Intent i,int f,int id){return 0;}
 public android.os.IBinder onBind(android.content.Intent i){return null;}
 public void onTimeout(int id,int type){} public void onTimeout(int id){}
 public void startForeground(int id,Notification n){ if(rejectForeground)throw new IllegalStateException("fgs");twoArg++; }
 public void startForeground(int id,Notification n,int type){if(rejectForeground)throw new IllegalStateException("fgs");threeArg++;}
 public void stopSelf(){stopped++;} public void stopSelf(int id){stopped++;}
 public void stopForeground(int flags){if(rejectRemove)throw new IllegalStateException("remove");removed++;}
}''',
'android.content.pm.ServiceInfo': 'public class ServiceInfo { public static final int FOREGROUND_SERVICE_TYPE_DATA_SYNC=1; }',
'android.os.Looper': 'public class Looper {public static Looper getMainLooper(){return new Looper();}}',
'android.os.Handler': '''public class Handler {
 public Handler(android.os.Looper looper){}
 public boolean postDelayed(Runnable r,long ms){return true;}
 public void removeCallbacks(Runnable r){}
}''',
'android.R': 'public class R { public static class drawable {public static final int stat_sys_download=1;} }',
'de.robv.android.xposed.XposedBridge': 'public class XposedBridge {}',
PKG+'.Entry': 'class Entry {static final String HOST="com.tencent.mm";}',
PKG+'.Features': 'class Features {static android.content.Context app;static ClassLoader loader;}',
PKG+'.Assets': 'class Assets {static final ThreadLocal<Boolean> SELF_QUERY=new ThreadLocal<>();static String anchorText(){return null;}}',
PKG+'.Veil': 'class Veil {static final String PKG="io.github.lex0m.lexin";static final String HOST="com.tencent.mm";}',
PKG+'.WorkDirWatcher': '''class WorkDirWatcher {
  static int installs,schedules;static long last=1L;
  static void install(android.content.Context c){installs++;}
  static void schedule(android.content.Context c){schedules++;}
  static boolean canWork(android.content.Context c){return true;}
  static long lastAt(){return last;}
}''',
PKG+'.Log': 'class Log {static void d(String s){} static void a(String s){}}',

'org.json.JSONObject': '''public class JSONObject {
 private final java.util.Map<String,Object> data=new java.util.LinkedHashMap<>();
 public JSONObject(){} public JSONObject(String text){if(!text.equals("{}"))throw new IllegalArgumentException("test parser intentionally absent");}
 public JSONObject put(String k,Object value){data.put(k,value);return this;}
 public Object opt(String k){return data.get(k);}
 public JSONObject optJSONObject(String k){Object v=data.get(k);return v instanceof JSONObject?(JSONObject)v:null;}
 public JSONArray optJSONArray(String k){Object v=data.get(k);return v instanceof JSONArray?(JSONArray)v:null;}
 public String optString(String k,String def){Object v=data.get(k);return v instanceof String?(String)v:def;}
 public java.util.Iterator<String> keys(){return data.keySet().iterator();}
 public int length(){return data.size();}
 public String toString(){return "{}";}
}''',
'org.json.JSONArray': '''public class JSONArray {
 private final java.util.List<Object> data=new java.util.ArrayList<>();
 public JSONArray put(Object value){data.add(value);return this;}
 public int length(){return data.size();}
 public String optString(int i,String def){return i>=0&&i<data.size()&&data.get(i) instanceof String?(String)data.get(i):def;}
 public String getString(int i){return (String)data.get(i);}
}''',
PKG+'.Storage': '''class Storage {
 static int reads,writes;static String lastKey;
 static String str(String key,String def){if(key==null)throw new AssertionError("null key");reads++;lastKey=key;return def;}
 static void setStr(String key,String value){if(key==null)throw new AssertionError("null key");writes++;lastKey=key;}
}''',
PKG+'.AutoScan': '''class AutoScan {
 static java.util.List<String> candidates(String slot){return new java.util.ArrayList<>();}
 static void markUnresolved(String slot){}static void reset(){}static void schedule(){}
}''',
PKG+'.Loaders': '''class Loaders {
 static Class<?> load(String name){try{return Class.forName(name);}catch(Throwable t){return null;}}
}''',
PKG+'.DexFind': '''class DexFind {
 static java.util.List<String> findClasses(ClassLoader cl,String pkg,boolean exact,String[] strings){return new java.util.ArrayList<>();}
 static boolean available(){return true;}
 static String status(){return "";}
}''',
PKG+'.CompatMain': '''public class CompatMain {
 static void ok(boolean value,String why){if(!value)throw new AssertionError(why);}
 static void writeZip(java.io.File f,String entry)throws Exception{
  if(f.exists()&&!f.delete())throw new AssertionError("cannot reset fixture apk");
  java.util.zip.ZipOutputStream z=new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(f));
  z.putNextEntry(new java.util.zip.ZipEntry(entry));z.write(1);z.closeEntry();z.close();
 }
 public static void main(String[] args)throws Exception {
  android.content.Context c=new android.content.Context();
  String scenario=args[0];
  if(scenario.equals("anchors")) {
   Features.app=c;c.pm.failures=Integer.MAX_VALUE;c.pm.info.versionName="8.0.80(3220)";c.pm.info.longCode=3220;
   org.json.JSONObject slots=new org.json.JSONObject().put("fixture","java.lang.String");
   org.json.JSONObject versions=new org.json.JSONObject().put("8.0.80",new org.json.JSONObject().put("slots",slots));
   for(String field:new String[]{"versions","rules","loaded"}){
    java.lang.reflect.Field f=Anchors.class.getDeclaredField(field);f.setAccessible(true);
    f.set(null,field.equals("versions")?versions:field.equals("rules")?new org.json.JSONObject():Boolean.TRUE);
   }
   ok(Anchors.all("fixture").isEmpty(),"unknown version should not select random mappings");
   ok(Storage.reads==0 && WxVersion.cacheKey()==null,"unknown version shared persisted cache");
   c.pm.failures=0;
   ok(Anchors.all("fixture").contains(String.class),"metadata recovery did not invalidate miss cache");
   ok(Anchors.source("fixture").equals("table"),"suffix did not use exact numeric table");
   ok(WxVersion.cacheKey().equals("ax2_8.0.80(3220)_3220"),"cache identity incorrect");
   ok(Storage.reads>0 && Storage.lastKey.equals(WxVersion.cacheKey()),"learned lookup not version isolated");
   Anchors.learn("fixture","java.lang.String");ok(Storage.writes==1,"versioned learn not persisted");
   Anchors.forget();ok(Storage.writes==2,"forget did not clear versioned entry");
  } else if(scenario.equals("metadata")) {
   WxVersion.init(null);c.pm.failures=1;
   c.pm.info.versionName="8.0.80(3220)";c.pm.info.longCode=3220;
   WxVersion.init(c);ok(WxVersion.name().isEmpty(),"failed lookup should stay unknown");
   ok(HostInfo.versionCode(c)==3220,"retry failed");
   ok(WxVersion.tableName().equals("8.0.80"),"table name should normalize suffix");
   ok(HostInfo.versionName(c).equals(WxVersion.name()),"two readers disagree");
   int calls=c.pm.calls;WxVersion.init(c);ok(c.pm.calls==calls,"success should cache");
   ok(WxVersion.atLeast(8,0,80) && !WxVersion.atLeast(8,0,81),"version comparison");
   ok(WxVersion.parse("8.0.80.1")[2]==80,"four-segment version must map to its 3-part table");
   ok(WxVersion.parse("8.0.80.1")[0]==8,"four-segment major");
   for(String invalid:new String[]{"bad","8.0.bad","9999999999999999999.0.80"})
    ok(WxVersion.parse(invalid)[0]==0,"malformed version partially accepted: "+invalid);
   ok(WxVersion.parse("8.0.81-beta")[2]==81,"text suffix rejected");
  } else if(scenario.equals("longcode")) {
   c.pm.info.versionName="8.0.81";c.pm.info.longCode=(1L<<32)+3220;WxVersion.init(c);
   ok(WxVersion.longCode()==(1L<<32)+3220,"long code truncated");
   ok(WxVersion.code()==0,"legacy int must not alias 3220");
   ok(WxVersion.label().contains("4294970516"),"full code not in label");
  } else if(scenario.equals("framework")) {
   ok(Compat.framework().equals(Compat.FW_NOT_READY),"premature framework conclusion");
   Features.app=c;
   c.pm.ai.sourceDir=args[1];c.pm.ai.splitSourceDirs=new String[]{args[2]};
   ok(Compat.framework().equals(Compat.FW_NPATCH),"split marker missed");
   ok(Compat.isRootless(),"embedded diagnostic absent");
   c.pm.failures=Integer.MAX_VALUE;
   ok(!Compat.snapshot(c).contains("微信"),"fixture expected unknown version initially");
   c.pm.failures=0;c.pm.info.versionName="8.0.80";c.pm.info.longCode=3220;
   ok(Compat.snapshot(c).contains("微信 8.0.80"),"snapshot cached failed metadata permanently");

   ok(Compat.moduleInstalled(),"independent module allowed");
   ok(Compat.rootlessLimits().contains("依赖另行安装"),"capability inferred from label");
   c.pm.ai.splitSourceDirs=null;c.pm.ai.sourceDir=args[3];Compat.invalidate();
   ok(Compat.framework().equals(Compat.FW_LSPOSED),"filename incorrectly proves framework");
   ok(!Compat.isRootless(),"shared loader incorrectly proves embedded");
   c.pm.ai.sourceDir=args[1]+".missing";c.pm.ai.splitSourceDirs=new String[]{args[2]};
   ok(Compat.framework().equals(Compat.FW_NPATCH),"generic conclusion cached or unreadable base blocked split");

   android.os.Build.VERSION.SDK_INT=28;ok(Compat.sdkVerified(),"Android9 in documented range");
   android.os.Build.VERSION.SDK_INT=35;ok(Compat.sdkVerified(),"historical Android15 missing");
   android.os.Build.VERSION.SDK_INT=36;ok(Compat.sdkVerified(),"Android16 in documented range");
   android.os.Build.VERSION.SDK_INT=37;ok(Compat.sdkVerified(),"Android17 in documented range");
   android.os.Build.VERSION.SDK_INT=38;ok(!Compat.sdkVerified(),"Android18 outside verified range");
  } else if(scenario.equals("scanonce")) {
   java.io.File f=new java.io.File(args[1]);
   writeZip(f,"plain.txt");
   Features.app=c;c.pm.ai.sourceDir=f.getPath();c.pm.ai.splitSourceDirs=null;
   ok(Compat.framework().equals(Compat.FW_LSPOSED),"plain host must stay generic");
   writeZip(f,"assets/lspatch/loader.dex");
   ok(Compat.framework().equals(Compat.FW_LSPOSED),"same apk path rescanned on every call");
   Compat.invalidate();
   ok(Compat.framework().equals(Compat.FW_LSPATCH),"invalidate did not rescan replaced apk");
  } else if(scenario.equals("service")) {
   int sdk=Integer.parseInt(args[1]);android.os.Build.VERSION.SDK_INT=sdk;
   WorkService s=new WorkService();s.onCreate();
   ok(s.stopped==0 && WorkDirWatcher.installs==1,"normal service failed");
   ok((sdk>=29?s.threeArg:s.twoArg)==1,"wrong startForeground overload");
   ok(s.onStartCommand(null,0,4)==android.app.Service.START_NOT_STICKY,"unexpected restart loop");
   s.onTimeout(4,1);ok(s.stopped==1 && s.removed==1,"timeout must stop service");
   ok(s.starts==0,"timeout restarted service");
   WorkService failed=new WorkService();failed.rejectForeground=true;int installs=WorkDirWatcher.installs;
   failed.onCreate();ok(failed.stopped==1 && WorkDirWatcher.installs==installs,"foreground rejection continued work");
   failed.onStartCommand(null,0,5);ok(failed.stopped==2,"rejected service not stopped");
   WorkService removal=new WorkService();removal.rejectRemove=true;
   try{removal.onTimeout(1);}catch(IllegalStateException expected){}
   ok(removal.stopped==1,"stopSelf skipped when notification cleanup threw");
  } else if(scenario.equals("boot")) {
   int sdk=Integer.parseInt(args[1]);android.os.Build.VERSION.SDK_INT=sdk;
   int before=WorkDirWatcher.schedules;
   new BootReceiver().onReceive(c,new android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED));
   ok(c.starts==(sdk>=35?0:1),"boot dataSync restriction mishandled");
   ok(WorkDirWatcher.schedules==before+1,"boot must reschedule persisted mail job");
   c.pm.ai.targetSdkVersion=34;
   new BootReceiver().onReceive(c,new android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED));
   ok(c.starts==(sdk>=35?1:2),"restriction must account for target SDK");
   ok(WorkDirWatcher.schedules==before+2,"targetSdk 34 boot must also reschedule job");
  } else throw new AssertionError(scenario);
 }
}'''
}


class CompatTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp=tempfile.TemporaryDirectory(prefix='lexin compatibility ')
        cls.root=Path(cls.tmp.name)
        files=[]
        for qname,body in STUBS.items():
            f=cls.root.joinpath(*qname.split('.')).with_suffix('.java')
            f.parent.mkdir(parents=True,exist_ok=True)
            f.write_text('package '+qname.rsplit('.',1)[0]+';\n'+body)
            files.append(str(f))
        for name in ('WxVersion','HostInfo','Compat','WorkService','BootReceiver','Anchors'):
            files.append(str(PROJECT/'src/io/github/lex0m/lexin'/f'{name}.java'))
        cls.classes=cls.root/'classes';cls.classes.mkdir()
        run=subprocess.run(['javac','--release','11','-encoding','UTF-8','-d',str(cls.classes),*files],
                           text=True,capture_output=True,timeout=60)
        if run.returncode:
            cls.tmp.cleanup();raise AssertionError(run.stdout+run.stderr)
    @classmethod
    def tearDownClass(cls):cls.tmp.cleanup()
    def run_scenario(self,*args):
        result=subprocess.run(['java','-cp',str(self.classes),PKG+'.CompatMain',*args],
                              text=True,capture_output=True,timeout=30)
        self.assertEqual(result.returncode,0,result.stdout+result.stderr)
    def test_anchors_recover_unknown_cache_and_use_suffix_table(self):self.run_scenario('anchors')
    def test_metadata_retry_and_normalization(self):self.run_scenario('metadata')
    def test_full_long_version(self):self.run_scenario('longcode')
    def test_framework_base_split_and_false_positive(self):
        import zipfile
        base=self.root/'base.apk';split=self.root/'split.apk';renamed=self.root/'lspatched-name-only.apk'
        for path,entry in ((base,'plain'),(split,'assets/npatch/loader.bin'),(renamed,'plain')):
            with zipfile.ZipFile(path,'w') as z:z.writestr(entry,b'fixture')
        self.run_scenario('framework',str(base),str(split),str(renamed))
    def test_injected_scan_cached_per_apk(self):
        self.run_scenario('scanonce', str(self.root / 'scan-once.apk'))
    def test_service_lifecycle_api28_through36(self):
        for sdk in (28,29,31,33,34,35,36):
            with self.subTest(sdk=sdk):self.run_scenario('service',str(sdk))
    def test_boot_fgs_api28_through36(self):
        for sdk in (28,31,34,35,36):
            with self.subTest(sdk=sdk):self.run_scenario('boot',str(sdk))

if __name__=='__main__':unittest.main(verbosity=2)

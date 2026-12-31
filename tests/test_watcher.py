"""Runs actual directory observer registration with API-gated media collection stubs."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_compat import STUBS as BASE_STUBS, PKG, PROJECT

STUBS = {k:v for k,v in BASE_STUBS.items() if k not in (PKG+'.WorkDirWatcher', PKG+'.CompatMain')}
STUBS.update({
'android.net.Uri': '''public class Uri {
 public final String value;public Uri(String v){value=v;}
 public static Uri parse(String v){return new Uri(v);}
 public String toString(){return value;}
}''',
'android.os.Looper': 'public class Looper {public static Looper getMainLooper(){return new Looper();}}',
'android.os.Handler': 'public class Handler {public Handler(Looper looper){}}',
'android.database.Cursor': 'public interface Cursor {}',
'android.content.Context': '''public class Context {
 public static final String NOTIFICATION_SERVICE="notification",JOB_SCHEDULER_SERVICE="jobscheduler";
 public android.content.pm.PackageManager pm=new android.content.pm.PackageManager();
 public int starts; public boolean rejectStart;
 public android.content.pm.PackageManager getPackageManager(){return pm;}
 public android.content.pm.ApplicationInfo getApplicationInfo(){return pm.ai;}
 public java.io.File getFilesDir(){return new java.io.File("fixture-files");}
 public Object getSystemService(String name){return null;}
 public void startForegroundService(android.content.Intent i){starts++;}
 public int checkSelfPermission(String p){return 0;}
}''',
'android.database.ContentObserver': '''public class ContentObserver {
 public ContentObserver(android.os.Handler handler){}
 public void onChange(boolean change,android.net.Uri uri){}
}''',
'android.content.ContentResolver': '''public class ContentResolver {
 public int registrations,failures;public android.net.Uri lastUri;
 public void registerContentObserver(android.net.Uri uri,boolean all,android.database.ContentObserver observer){
  registrations++;if(failures>0){failures--;throw new SecurityException("not ready");}lastUri=uri;
 }
 public java.io.InputStream openInputStream(android.net.Uri uri){return null;}
 public int delete(android.net.Uri uri,String where,String[] args){return 0;}
}''',
'android.os.Environment': '''public class Environment {
 public static final String DIRECTORY_DOWNLOADS="Download";
 public static java.io.File getExternalStoragePublicDirectory(String dir){return new java.io.File("fixture-absent");}
 public static boolean isExternalStorageManager(){return false;}
}''',
'android.provider.MediaStore': '''public class MediaStore {
 public static class Files {public static android.net.Uri getContentUri(String volume){return new android.net.Uri("files:"+volume);}}
 public static class Downloads {
  public static final android.net.Uri EXTERNAL_CONTENT_URI=uri();
  static android.net.Uri uri(){
   if(android.os.Build.VERSION.SDK_INT<29)throw new AssertionError("API29 class touched on old SDK");
   return new android.net.Uri("downloads");
  }
 }
}''',
'android.provider.Settings': '''public class Settings {
 public static final String ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION="manage.app",ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION="manage.all";
}''',
PKG+'.VoiceExport': '''class VoiceExport {
 static final int MAX_INPUT=1024;
 static class R {String err,shown;long size;boolean ok(){return false;}}
 static R convert(android.content.Context c,byte[] data,String name,int rate){return new R();}
}''',
PKG+'.Notice': 'class Notice {static void done(android.content.Context c,String name,long size){} static void askAllFiles(android.content.Context c){}}',
'android.app.job.JobScheduler': 'public class JobScheduler {public void cancel(int id){} public int schedule(android.app.job.JobInfo i){return 1;} public java.util.List<android.app.job.JobInfo> getAllPendingJobs(){return new java.util.ArrayList<>();}}',
'android.app.job.JobInfo': '''public class JobInfo {
 public static final int NETWORK_TYPE_NONE=0;
  public int getId(){return 0;}
  public static class Builder {
  public Builder(int id,android.content.ComponentName c){}
  public Builder setPeriodic(long ms){return this;}
  public Builder setPersisted(boolean b){return this;}
  public Builder setRequiredNetworkType(int t){return this;}
  public JobInfo build(){return new JobInfo();}
 }
}''',
'android.content.ComponentName': 'public class ComponentName {public ComponentName(android.content.Context c,Class<?> k){}}',
PKG+'.WatchJob': 'public class WatchJob {}',
PKG+'.WatcherMain': '''public class WatcherMain {
 static void ok(boolean b,String msg){if(!b)throw new AssertionError(msg);}
 public static void main(String[] args)throws Exception {
  android.os.Build.VERSION.SDK_INT=Integer.parseInt(args[0]);
  android.content.Context c=new android.content.Context();
  c.resolver.failures=1;
  WorkDirWatcher.install(c);
  java.lang.reflect.Field armed=WorkDirWatcher.class.getDeclaredField("armed");armed.setAccessible(true);
  ok(!armed.getBoolean(null),"failed registration permanently armed");
  WorkDirWatcher.install(c);ok(armed.getBoolean(null),"registration did not recover");
  ok(c.resolver.registrations==2,"registration not retried");
  ok(c.resolver.lastUri.toString().equals(android.os.Build.VERSION.SDK_INT<29?"files:external":"downloads"),"wrong media URI");
  WorkDirWatcher.install(c);ok(c.resolver.registrations==2,"duplicate observer registered");
 }
}'''
})
STUBS['android.content.Context']=STUBS['android.content.Context'].replace(
 'public int starts; public boolean rejectStart;',
 '''public int starts; public boolean rejectStart;
 public ContentResolver resolver=new ContentResolver();
 public Context getApplicationContext(){return this;}
 public ContentResolver getContentResolver(){return resolver;}
 public String getPackageName(){return "io.github.lex0m.lexin";}
 public void startActivity(Intent i){}''')
STUBS['android.content.Intent']=STUBS['android.content.Intent'].replace(
 ' String action;',
 ''' public static final int FLAG_ACTIVITY_NEW_TASK=1;
 public Intent setData(android.net.Uri uri){return this;}
 public Intent addFlags(int flags){return this;}
 String action;''')


class WatcherTests(unittest.TestCase):
 def test_registration_recovery_and_api_uri(self):
  with tempfile.TemporaryDirectory(prefix='lexin observer ') as d:
   root=Path(d);files=[]
   for name,body in STUBS.items():
    f=root.joinpath(*name.split('.')).with_suffix('.java');f.parent.mkdir(exist_ok=True,parents=True)
    f.write_text('package '+name.rsplit('.',1)[0]+';\n'+body);files.append(str(f))
   classes=root/'classes';classes.mkdir()
   files.append(str(PROJECT/'src/io/github/lex0m/lexin/WorkDirWatcher.java'))
   run=subprocess.run(['javac','--release','11','-encoding','UTF-8','-d',str(classes),*files],text=True,capture_output=True,timeout=60)
   self.assertEqual(run.returncode,0,run.stdout+run.stderr)
   for sdk in (28,29,30,33,35,36):
    with self.subTest(sdk=sdk):
     run=subprocess.run(['java','-cp',str(classes),PKG+'.WatcherMain',str(sdk)],text=True,capture_output=True,timeout=30)
     self.assertEqual(run.returncode,0,run.stdout+run.stderr)

if __name__=='__main__':unittest.main(verbosity=2)

"""Run the production boot receivers against a fake clock, package manager and alarm."""
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET

main = Path(__file__).resolve().parents[1] / 'app/src/main'
source = (main / 'java/xiao/bu/tv/BootReceiver.java').read_text(encoding='utf8')
android = '{http://schemas.android.com/apk/res/android}'
receivers = {r.get(android + 'name'): r for r in ET.parse(main / 'AndroidManifest.xml').iter('receiver')}
assert receivers['.BootReceiver'].get(android + 'exported') == 'false'
assert receivers['.BootReceiver$NetworkReady'].get(android + 'enabled') == 'false'
assert receivers['.BootReceiver$NetworkReady'].get(android + 'exported') == 'false'
assert receivers['.BootReceiver$TvStartup'].get(android + 'permission') == 'android.permission.RECEIVE_BOOT_COMPLETED'
for name, receiver in receivers.items():
    if name.startswith('.BootReceiver'):
        for action in receiver.iter('action'):
            value = action.get(android + 'name')
            assert value in source or value == 'android.intent.action.BOOT_COMPLETED', value

check = r"""
package xiao.bu.tv;
import java.util.*;
abstract class BroadcastReceiver { public abstract void onReceive(Context c, Intent i); }
class MainActivity { static String PREFERENCES="prefs", AUTO_START="auto"; }
class AppLog { static void i(String t,String s){} static void w(String t,String s,Throwable e){} }
class SystemClock { static long now; static long elapsedRealtime(){return now;} }
class Build { static class VERSION { static int SDK_INT; } }
class Settings { static class Global {
    static String BOOT_COUNT="boot"; static int getInt(Object resolver,String key,int fallback){return 12;}
} }
class Intent {
    static final String ACTION_BOOT_COMPLETED="android.intent.action.BOOT_COMPLETED";
    static final String ACTION_MAIN="android.intent.action.MAIN", CATEGORY_LAUNCHER="android.intent.category.LAUNCHER";
    static int FLAG_ACTIVITY_NEW_TASK=1, FLAG_ACTIVITY_CLEAR_TOP=2, FLAG_ACTIVITY_SINGLE_TOP=4;
    String action,category; Class<?> target;
    Intent(Context c,Class<?> t){target=t;}
    Intent addFlags(int flags){return this;}
    Intent setAction(String a){action=a;return this;}
    Intent addCategory(String c){category=c;return this;}
    String getAction(){return action;}
}
class PendingIntent {
    static int FLAG_CANCEL_CURRENT=1,FLAG_NO_CREATE=2,FLAG_IMMUTABLE=4;
    Intent intent;
    static PendingIntent getBroadcast(Context c,int r,Intent i,int flags) {
        if((flags&FLAG_NO_CREATE)!=0) return c.alarm.pending;
        PendingIntent p=new PendingIntent(); p.intent=i; return p;
    }
    void cancel(){}
}
class AlarmManager {
    static final int ELAPSED_REALTIME=3;
    PendingIntent pending; long due;
    void setExact(int type,long when,PendingIntent p){assert Build.VERSION.SDK_INT>=19;set(type,when,p);}
    void set(int type,long when,PendingIntent p){pending=p;due=when;}
    void cancel(PendingIntent p){if(p==pending)pending=null;}
}
class ComponentName {Class<?> type; ComponentName(Context c,Class<?> t){type=t;}}
class PackageManager {
    static int COMPONENT_ENABLED_STATE_DEFAULT=0, COMPONENT_ENABLED_STATE_ENABLED=1,
            COMPONENT_ENABLED_STATE_DISABLED=2,DONT_KILL_APP=1;
    Map<Class<?>,Integer> states=new HashMap<>();
    int getComponentEnabledSetting(ComponentName n){return states.getOrDefault(n.type,0);}
    void setComponentEnabledSetting(ComponentName n,int state,int flags){states.put(n.type,state);}
}
class SharedPreferences {
    Map<String,Object> values=new HashMap<>();
    boolean getBoolean(String k,boolean v){return (boolean)values.getOrDefault(k,v);}
    String getString(String k,String v){return (String)values.getOrDefault(k,v);}
    int getInt(String k,int v){return (int)values.getOrDefault(k,v);}
    long getLong(String k,long v){return (long)values.getOrDefault(k,v);}
    Editor edit(){return new Editor();}
    class Editor {
        Editor putBoolean(String k,boolean v){values.put(k,v);return this;}
        Editor putInt(String k,int v){values.put(k,v);return this;}
        Editor putString(String k,String v){values.put(k,v);return this;}
        Editor putLong(String k,long v){values.put(k,v);return this;}
        Editor remove(String k){values.remove(k);return this;}
        void apply(){}
    }
}
class NetworkInfo {int type; boolean connected; int getType(){return type;} boolean isConnected(){return connected;}}
class ConnectivityManager {
    static int TYPE_WIFI=1, TYPE_ETHERNET=9;
    NetworkInfo link=new NetworkInfo(); NetworkInfo getActiveNetworkInfo(){return link;}
}
class Context {
    static int MODE_PRIVATE=0; static String ALARM_SERVICE="alarm",CONNECTIVITY_SERVICE="net";
    SharedPreferences prefs=new SharedPreferences(); AlarmManager alarm=new AlarmManager();
    PackageManager pm=new PackageManager(); ConnectivityManager net=new ConnectivityManager();
    int calls; boolean blocked;
    SharedPreferences getSharedPreferences(String name,int mode){return prefs;}
    Object getSystemService(String name){return name.equals(ALARM_SERVICE)?alarm:net;}
    Context getApplicationContext(){return this;} Object getContentResolver(){return this;}
    PackageManager getPackageManager(){return pm;}
    void startActivity(Intent i){
        assert i.target==MainActivity.class && Intent.ACTION_MAIN.equals(i.action)
            && Intent.CATEGORY_LAUNCHER.equals(i.category);
        calls++;if(blocked)throw new SecurityException();
    }
}
class NtvApplication extends Context {
    boolean visible;
    boolean hasVisibleActivities(){return visible;}
}
class Check {
    static BootReceiver boot=new BootReceiver();
    static BootReceiver.TvStartup tv=new BootReceiver.TvStartup();
    static BootReceiver.NetworkReady net=new BootReceiver.NetworkReady();
    static Intent signal(String a){return new Intent(null,null).setAction(a);}
    static Intent standard=signal(Intent.ACTION_BOOT_COMPLETED), vendor=signal("android.intent.action.LETV_SCREENON");
    static Intent wifi=signal("android.net.wifi.STATE_CHANGE");
    static NtvApplication fresh(){
        SystemClock.now=20000;
        // Each fake application has a new PackageManager, just as after a process restart.
        try {
            java.lang.reflect.Field cached = BootReceiver.class.getDeclaredField("receiversEnabled");
            cached.setAccessible(true);
            cached.set(null, null);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        NtvApplication c=new NtvApplication(); c.prefs.edit().putBoolean("auto",true).apply();
        if (Build.VERSION.SDK_INT<29) BootReceiver.setDelaySeconds(c,0);
        return c;
    }
    public static void main(String[] args){
        for(int sdk:new int[]{15,19,25,26,28,29,34}){
            Build.VERSION.SDK_INT=sdk;
            NtvApplication c=new NtvApplication();
            assert BootReceiver.delaySeconds(c)==(sdk>=26&&sdk<29?6:0);
            try { BootReceiver.setDelaySeconds(c,3600); throw new AssertionError(); }
            catch(IllegalArgumentException expected) {}
            boot.onReceive(c,standard);tv.onReceive(c,vendor);assert c.calls==0;
            BootReceiver.setEnabled(c,true);boot.onReceive(c,standard);assert c.calls==0;
            assert (c.pm.states.getOrDefault(BootReceiver.NetworkReady.class,0)==1)==(sdk<26);
            c=fresh();boot.onReceive(c,null);tv.onReceive(c,signal("xiao.bu.tv.BOOT_RETRY"));assert c.calls==0;
            tv.onReceive(c,vendor);boot.onReceive(c,standard);assert c.calls==1;
            assert (c.alarm.pending!=null)==(sdk<29);
            BootReceiver.onForeground(c);assert c.alarm.pending==null;
            SystemClock.now+=8000;boot.onReceive(c,signal("xiao.bu.tv.BOOT_RETRY"));assert c.calls==1;
            Intent quick=signal("android.intent.action.QUICKBOOT_POWERON");
            boot.onReceive(c,quick);assert c.calls==1;
            SystemClock.now+=121000;boot.onReceive(c,quick);boot.onReceive(c,quick);assert c.calls==2;
            c=fresh();BootReceiver.onForeground(c);boot.onReceive(c,standard);assert c.calls==0;
            c=fresh();SystemClock.now=130000;tv.onReceive(c,vendor);assert c.calls==0;
            boot.onReceive(c,standard);assert c.calls==1;
            c=fresh();c.visible=true;boot.onReceive(c,standard);c.visible=false;tv.onReceive(c,vendor);assert c.calls==0;
            c=fresh();c.net.link.connected=true;net.onReceive(c,wifi);assert c.calls==0;
            c.net.link.type=1;c.net.link.connected=false;net.onReceive(c,wifi);assert c.calls==0;
            c.net.link.connected=true;net.onReceive(c,wifi);assert c.calls==(sdk<26?1:0);
            boot.onReceive(c,standard);assert c.calls==1;
            c=fresh();c.net.link.type=9;c.net.link.connected=true;SystemClock.now=120001;
            net.onReceive(c,wifi);assert c.calls==0;
            SystemClock.now=40000;net.onReceive(c,signal("mitv.network.ethernet.action.ETHERNET_STATE_CHANGED"));
            assert c.calls==(sdk<26?1:0);
            if(sdk>=29)continue;
            for(int delay:new int[]{3,6,10}){
                c=fresh(); BootReceiver.setDelaySeconds(c,delay);
                boot.onReceive(c,standard);tv.onReceive(c,vendor);
                assert c.calls==0 && c.alarm.due==20000+delay*1000;
                Intent deferred=c.alarm.pending.intent;
                SystemClock.now=c.alarm.due-1;boot.onReceive(c,deferred);assert c.calls==0;
                SystemClock.now++;boot.onReceive(c,deferred);assert c.calls==1;
                boot.onReceive(c,deferred);assert c.calls==1;
                BootReceiver.onForeground(c);assert c.alarm.pending==null;
                SystemClock.now+=6000;boot.onReceive(c,deferred);assert c.calls==1;
                c=fresh();BootReceiver.setDelaySeconds(c,delay);boot.onReceive(c,standard);
                BootReceiver.onForeground(c);SystemClock.now+=delay*1000;boot.onReceive(c,deferred);
                assert c.calls==0 && c.alarm.pending==null;
                c=fresh();BootReceiver.setDelaySeconds(c,delay);boot.onReceive(c,standard);
                BootReceiver.setEnabled(c,false);SystemClock.now+=delay*1000;boot.onReceive(c,deferred);
                assert c.calls==0 && c.alarm.pending==null;
                c=fresh();BootReceiver.setDelaySeconds(c,delay);c.alarm=null;
                boot.onReceive(c,standard);assert c.calls==1;
            }
            c=fresh();c.blocked=true;boot.onReceive(c,standard);assert c.calls==1;
            Intent retry=c.alarm.pending.intent; c.blocked=false;
            SystemClock.now=c.alarm.due-1;boot.onReceive(c,retry);assert c.calls==1;
            SystemClock.now++;boot.onReceive(c,retry);assert c.calls==2;
            SystemClock.now+=6000;boot.onReceive(c,retry);assert c.calls==2;
            c=fresh();boot.onReceive(c,standard);SystemClock.now+=31000;boot.onReceive(c,retry);assert c.calls==1;
            c=fresh();boot.onReceive(c,standard);BootReceiver.setEnabled(c,false);
            SystemClock.now+=6000;boot.onReceive(c,retry);assert c.calls==1 && c.alarm.pending==null;
            assert c.pm.states.get(BootReceiver.class)==2;
        }
        System.out.println("PASS boot opt-in, desktop delay, LAN, duplicate suppression, retry, expiry and cancellation");
    }
}
"""
with tempfile.TemporaryDirectory() as folder:
    src = Path(folder) / 'BootReceiver.java'
    src.write_text(re.sub(r'^import android\..*$', '', source, flags=re.M), encoding='utf8')
    test = Path(folder) / 'Check.java'
    test.write_text(check, encoding='utf8')
    subprocess.run(['javac', '-encoding', 'UTF-8', '-d', folder, str(src), str(test)], check=True)
    subprocess.run(['java', '-ea', '-cp', folder, 'xiao.bu.tv.Check'], check=True)

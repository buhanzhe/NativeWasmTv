"""Run the real TXT/M3U parser and bucket deduplication against hash-routed radio channels."""
from pathlib import Path
import os, subprocess, tempfile, re

root = Path(__file__).resolve().parents[1]
src = root / 'app/src/main/java/xiao/bu/tv'
production = (src/'PlaylistManager.java').read_text(encoding='utf-8')

def method(signature):
    start = production.index(signature)
    end = production.index('{', start) + 1
    depth = 1
    while depth:
        depth += (production[end] == '{') - (production[end] == '}')
        end += 1
    return production[start:end]

signatures = [
    '    private static ChannelCatalog.Group[] parse(byte[] bytes, String base)',
    '    private static String decode(byte[] bytes)',
    '    private static void add(Map<String, ChannelBucket>',
    '    static String channelNumber(', '    private static boolean isChannelNumber(',
    '    private static String normalizeGroupTitle(',
    '    private static String canonicalChannelName(', '    private static String canonicalText(',
    '    private static final class ChannelBucket', '    private static boolean isStreamUrl(',
    '    private static String emptyToDefault(', '    private static String attribute(',
]
constant=re.search(r'private static final Pattern CCTV_NAME\s*=.*?;',production,re.S).group(0)
harness = r'''package xiao.bu.tv;
import java.util.*;import java.io.*;import java.util.regex.*;
class JsonChannelPlaylist {
 static boolean isDocument(String text){return text.trim().startsWith("{");}
 static ChannelCatalog.Group[] parseDocument(String text,String base){throw new AssertionError("Unexpected JSON input");}
}
class PlaylistManager {
METHODS
 static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
 public static void main(String[] args)throws Exception{
  String prefix="webview://https://m.cnr.cn/#/subpages/pages/audioDetails/audioDetails?tabsIndex=0&index=";
  String[] names={"中国之声","经济之声","音乐之声"};String[] ids={"1","2","4"};
  String txt="广播电台,#genre#\n",m3u="#EXTM3U\n";
  String[] urls=new String[3];
  for(int i=0;i<3;i++){urls[i]=prefix+i+"&id="+ids[i];txt+=names[i]+","+urls[i]+"\n";m3u+="#EXTINF:-1 group-title=\"广播电台\","+names[i]+"\n"+urls[i]+"\n";}
  for(String body:new String[]{txt,"\ufeff"+txt.replace("\n","\r\n"),m3u,txt+txt}){
   ChannelCatalog.Group[] groups=parse(body.getBytes("UTF-8"),"");
   check(groups.length==1&&groups[0].channels.length==3,"Hash routes collapsed during import");
   for(int i=0;i<3;i++){Channel c=groups[0].channels[i];check(c.name.equals(names[i]),"Wrong name/order");check(c.urls.length==1&&c.urls[0].equals(urls[i]),"URL route/query/encoding changed");}
  }
  check(!Channel.sameSourceUrl(urls[0],urls[1]),"Different radio IDs merged");
  check(Channel.sameSourceUrl(urls[0],urls[0]),"Exact duplicate not deduplicated");
  check(!Channel.sameSourceUrl("webview://https://example.test/#/Live?id=A","webview://https://example.test/#/Live?id=a"),"Route values lost case");
  check(!Channel.sameSourceUrl("https://example.test/#!/radio/1","https://example.test/#!/radio/2"),"Unwrapped SPA routes merged");
  check(Channel.sameSourceUrl("https://example.test/live.m3u8#a","https://example.test/live.m3u8#b"),"Native media anchor aliases changed");
  check(Channel.sameSourceUrl("webview://https://tv.cctv.com/live/cctv1/","https://tv.cctv.com/live/cctv1/"),"Existing CCTV aliases changed");
  System.out.println("PASS three CNR channels survive TXT/M3U/BOM/CRLF/reimport; exact routes and media aliases preserved");
 }
}'''.replace('METHODS', constant+'\n'+'\n'.join(method(s) for s in signatures))

with tempfile.TemporaryDirectory() as folder:
    tmp = Path(folder)
    for name in ['Channel.java','IptvCatchup.java','MulticastPlaylist.java']:
        source = Path(os.environ.get('CHANNEL_SOURCE', str(src/name))) if name == 'Channel.java' else src/name
        (tmp/name).write_text(source.read_text(encoding='utf-8'),encoding='utf-8')
    (tmp/'PlaylistManager.java').write_text(harness,encoding='utf-8')
    # These fixtures have no JAR channels. The Android Uri dependency stays outside this parser test.
    (tmp/'JarChannelSource.java').write_text('package xiao.bu.tv; class JarChannelSource { static boolean matches(String value) { return false; } }', encoding='utf-8')
    (tmp/'ChannelCatalog.java').write_text('package xiao.bu.tv;class ChannelCatalog {static final int SOURCE_CUSTOM=3;static class Group {String title;Channel[] channels;Group(String t,int s,Channel[] c){title=t;channels=c;}}}',encoding='utf-8')
    jdk = Path(os.environ['JAVA_HOME'])/'bin'
    subprocess.run([str(jdk/'javac.exe'),'-encoding','UTF-8','-d',folder,*map(str,tmp.glob('*.java'))],check=True)
    subprocess.run([str(jdk/'java.exe'),'-cp',folder,'xiao.bu.tv.PlaylistManager'],check=True)

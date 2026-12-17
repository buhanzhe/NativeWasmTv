"""Run the actual catalog with a hidden favorites entry, including fallback and numbering."""
import os, subprocess, tempfile
from pathlib import Path
root=Path(__file__).resolve().parents[1]
source='''package xiao.bu.tv;
class GroupVisibilityCheck {
 static void ok(boolean v){if(!v)throw new AssertionError();}
 public static void main(String[] args){
  Channel a=new Channel("1","A","a","http://example.test/a.m3u8",null,null);
  Channel b=new Channel("2","B","b","http://example.test/b.m3u8",null,null);
  ChannelCatalog.Group first=new ChannelCatalog.Group("First",ChannelCatalog.SOURCE_CUSTOM,new Channel[]{a});
  ChannelCatalog.Group second=new ChannelCatalog.Group("Second",ChannelCatalog.SOURCE_CUSTOM,new Channel[]{b});
  ChannelCatalog.Group[] groups={first,second};
  ChannelCatalog.setFavoriteChannels(new Channel[]{b.asFavorite("Second\\u001fB\\u001fb",ChannelCatalog.SOURCE_CUSTOM)});
  ChannelCatalog.setCustomGroups(groups,true);
  ok(ChannelCatalog.GROUPS.length==3&&ChannelCatalog.GROUPS[0].source==ChannelCatalog.SOURCE_FAVORITES);
  ok(ChannelCatalog.displayNumber(0,0).equals("2")&&ChannelCatalog.displayNumber(1,0).equals("1")&&ChannelCatalog.displayNumber(2,0).equals("2"));
  for(int n=0;n<100;n++){
   ChannelCatalog.setCustomGroups(groups,false);
   ok(ChannelCatalog.GROUPS.length==2&&ChannelCatalog.GROUPS[0].title.equals("First"));
   ok(ChannelCatalog.displayNumber(0,0).equals("1")&&ChannelCatalog.displayNumber(1,0).equals("2"));
   ChannelCatalog.setFavoriteChannels(new Channel[]{b.asFavorite("Second\\u001fB\\u001fb",ChannelCatalog.SOURCE_CUSTOM)});
   ok(ChannelCatalog.GROUPS.length==2); // Updating favorites must not unhide it.
   ChannelCatalog.restorePlayableGroups();ok(ChannelCatalog.GROUPS.length==2);
   ChannelCatalog.setCustomGroups(groups,true);
   ok(ChannelCatalog.GROUPS[0].channels.length==1&&ChannelCatalog.displayNumber(0,0).equals("2"));
  }
  Channel[] importBuffer={a};
  ChannelCatalog.Group owned=new ChannelCatalog.Group("Import",ChannelCatalog.SOURCE_CUSTOM,importBuffer);
  ChannelCatalog.setCustomGroups(new ChannelCatalog.Group[]{owned},false);
  importBuffer[0]=null;
  ChannelCatalog.GROUPS=new ChannelCatalog.Group[0];
  ok(ChannelCatalog.playableGroupIndex(ChannelCatalog.GROUPS, -1)==-1);
  ChannelCatalog.Group[] restored=ChannelCatalog.restorePlayableGroups();
  ChannelCatalog.GROUPS=new ChannelCatalog.Group[]{null};
  ok(ChannelCatalog.playableGroupIndex(restored, 99)==0&&restored[0].channels[0]==a);
  ChannelCatalog.setFavoriteChannels(new Channel[0]);
  ChannelCatalog.setCustomGroups(new ChannelCatalog.Group[]{new ChannelCatalog.Group("Empty",1,new Channel[]{null})},true);
  ok(ChannelCatalog.playableGroupIndex(ChannelCatalog.GROUPS,0)==1);
  ChannelCatalog.setFavoriteChannels(new Channel[]{b});
  ChannelCatalog.setCustomGroups(new ChannelCatalog.Group[0],false);
  ok(ChannelCatalog.GROUPS.length>0&&ChannelCatalog.GROUPS[ChannelCatalog.firstPlayableGroupIndex()].channels.length>0);
  for(ChannelCatalog.Group g:ChannelCatalog.GROUPS)ok(g.source!=ChannelCatalog.SOURCE_FAVORITES);
  ChannelCatalog.setCustomGroups(new ChannelCatalog.Group[0],true);
  ok(ChannelCatalog.GROUPS[0].source==ChannelCatalog.SOURCE_FAVORITES&&ChannelCatalog.GROUPS[0].channels.length==1);
  System.out.println("PASS 100 favorites hide/restore cycles, retained contents, numbering, hidden updates and playable fallback");
 }
}'''
with tempfile.TemporaryDirectory(prefix='ntv-group-visibility-') as temp:
    p=Path(temp)/'GroupVisibilityCheck.java';p.write_text(source,encoding='utf-8')
    java=Path(os.environ.get('JAVA_HOME',root/'.codex-tmp/jdk8/runtime/jdk8u504-b01'))/'bin'
    sources=[root/'app/src/main/java/xiao/bu/tv'/name for name in ['IptvCatchup.java','Channel.java','GroupPassword.java','ChannelCatalog.java']]
    subprocess.run([str(java/'javac.exe'),'-encoding','UTF-8','-d',temp]+list(map(str,sources))+[str(p)],check=True)
    subprocess.run([str(java/'java.exe'),'-cp',temp,'xiao.bu.tv.GroupVisibilityCheck'],check=True)

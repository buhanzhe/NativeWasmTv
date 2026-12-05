package xiao.bu.channel.bl;

import org.json.*;

/** A small UI projection; preserve API identifiers without copying complete response trees. */
final class BlItem {
    final JSONObject raw;final String kind,title,picture,owner,id;final long count,duration,danmakuCount;
    BlItem(JSONObject v,String expected){
        raw=v;String type=expected;
        JSONObject author=null;
        if(expected.equals("dynamic")){
            JSONObject modules=v.optJSONObject("modules");
            if(modules!=null){
                author=modules.optJSONObject("module_author");
                JSONObject dynamic=modules.optJSONObject("module_dynamic");
                JSONObject major=dynamic==null?null:dynamic.optJSONObject("major");
                JSONObject archive=major==null?null:major.optJSONObject("archive");
                if(archive!=null)v=archive;
            }
            type="video";
        }
        if(v.optLong("roomid")>0||v.optLong("room_id")>0)type="live";
        if(expected.equals("folder"))type="folder";
        if((expected.equals("user")||expected.equals("bili_user")))type="user";
        if(expected.equals("season")||expected.equals("media_bangumi"))type="season";
        kind=type;
        String bvid=v.optString("bvid");JSONObject history=v.optJSONObject("history");if(bvid.isEmpty()&&history!=null)bvid=history.optString("bvid");
        String aid=v.optString("aid",v.optString("id"));
        if(aid.isEmpty()&&isVideoHistory(history)&&history.optLong("oid")>0)aid=history.optString("oid");
        id=type.equals("folder")?v.optString("id"):type.equals("user")?v.optString("mid"):type.equals("season")?v.optString("season_id"):type.equals("live")?v.optString("roomid",v.optString("room_id")):bvid.isEmpty()?aid:bvid;
        title=BlUi.plain(v.optString("title",v.optString("uname",v.optString("name","视频"))));
        picture=v.optString("pic",v.optString("cover",v.optString("face",v.optString("user_cover",v.optString("keyframe","")))));
        if(author==null)author=v.optJSONObject("owner");
        if(author==null)author=v.optJSONObject("upper");
        if(author==null)author=v.optJSONObject("author");
        owner=author==null?v.optString("author",v.optString("uname",v.optString("upper_name",v.optString("author_name","")))):author.optString("name",author.optString("uname"));
        JSONObject stat=v.optJSONObject("stat");
        if(stat==null)stat=v.optJSONObject("cnt_info");
        long plays=metric(v.opt("play"),v.optLong("cnt",v.optLong("online",v.optLong("media_count",-1))));
        count=stat==null?plays:metric(stat.opt("view"),metric(stat.opt("play"),plays));
        long comments=v.optLong("video_review",v.optLong("danmaku",-1));
        danmakuCount=stat==null?comments:metric(stat.opt("danmaku"),comments);
        Object durationValue=v.has("duration")?v.opt("duration"):v.opt("duration_text");long d=0;if(durationValue instanceof Number)d=((Number)durationValue).longValue()*1000;else if(durationValue instanceof String){String[] parts=((String)durationValue).split(":");for(String p:parts)try{d=d*60+Long.parseLong(p);}catch(Exception ignored){}d*=1000;}duration=d;
    }
    boolean canLoadHistoryCount(){
        if(count>=0||!kind.equals("video"))return false;
        JSONObject history=raw.optJSONObject("history");
        return (history==null||isVideoHistory(history))&&id.matches("BV[A-Za-z0-9]{10}|[1-9][0-9]*");
    }
    private static boolean isVideoHistory(JSONObject history){
        if(history==null)return false;
        String business=history.optString("business","archive");
        return business.equals("archive")||business.equals("pgc");
    }
    private static long metric(Object value,long fallback){
        if(value instanceof Number){long number=((Number)value).longValue();return number>=0?number:fallback;}
        if(!(value instanceof String))return fallback;
        String text=((String)value).replace(",","").replace("播放","").replace("弹幕","").trim();
        long unit=1;
        if(text.endsWith("万"))unit=10000;
        else if(text.endsWith("亿"))unit=100000000;
        if(unit>1)text=text.substring(0,text.length()-1).trim();
        try{double number=Double.parseDouble(text);return number>=0&&!Double.isInfinite(number)?Math.round(number*unit):fallback;}
        catch(NumberFormatException ignored){return fallback;}
    }
}

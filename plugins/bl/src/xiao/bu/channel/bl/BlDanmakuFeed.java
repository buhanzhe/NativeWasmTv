package xiao.bu.channel.bl;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Fetch and merge at most three segments without replacing the visible text. */
final class BlDanmakuFeed {
    private static final class Segments {
        final LinkedHashMap<Integer,List<BlDanmakuData.Line>> pages=new LinkedHashMap<>();
        boolean legacy;
    }

    private final BlApi api;
    private final BlDanmaku view;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,10,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4));
    private final Set<Integer> pending=new HashSet<>();
    private Set<Integer> cached=Collections.emptySet();
    private Segments segments=new Segments();
    private volatile int generation;
    private volatile boolean closed;
    private long cid;
    private BlDanmakuData.Meta meta;
    private boolean legacy;
    String status="正在加载弹幕…";

    BlDanmakuFeed(BlApi api,BlDanmaku view){this.api=api;this.view=view;}

    void reset(long cid,long aid){
        int token=++generation;
        this.cid=cid;
        meta=null;
        legacy=false;
        pending.clear();
        cached=Collections.emptySet();
        segments=new Segments();
        worker.getQueue().clear();
        view.replaceLines(Collections.emptyList());
        status="正在加载弹幕…";
        worker.execute(()->{
            BlDanmakuData.Meta result;
            try{
                result=BlDanmakuData.meta(api.binary("/x/v2/dm/web/view",
                        BlApi.map("type","1","oid",""+cid,"pid",""+aid),256*1024));
            }catch(Exception error){
                if(current(token))api.diagnostics.record("弹幕元信息回退",error,"cid="+cid);
                result=new BlDanmakuData.Meta();
            }
            BlDanmakuData.Meta found=result;
            main.post(()->{
                if(!current(token))return;
                meta=found;
                if(meta.disabled)status="此视频已关闭弹幕";else update(0);
            });
        });
    }

    void update(long at){
        if(closed||meta==null||meta.disabled||legacy||!view.enabled())return;
        int page=(int)(at/meta.pageMs)+1;
        request(page);
        if(meta.total==0||page<meta.total)request(page+1);
    }

    private boolean current(int token){return !closed&&token==generation;}

    private void request(int page){
        if(page<1||meta.total>0&&page>meta.total||cached.contains(page)||!pending.add(page))return;
        int token=generation;
        long id=cid;
        Segments target=segments;
        try{worker.execute(()->load(target,token,id,page));}
        catch(RejectedExecutionException queued){pending.remove(page);}
    }

    private void load(Segments target,int token,long id,int page){
        if(!current(token)||target.legacy)return;
        List<BlDanmakuData.Line> loaded;
        String problem="";
        try{
            loaded=BlDanmakuData.protobuf(api.binary("/x/v2/dm/wbi/web/seg.so",
                    BlApi.map("type","1","oid",""+id,"segment_index",""+page),4*1024*1024));
        }catch(Exception failure){
            if(!current(token))return;
            api.diagnostics.record("分段弹幕回退 XML",failure,"cid="+id+"; 分段="+page);
            try{
                loaded=BlDanmakuData.xml(api.bytes(api.endpoint(BlApi.API,"/x/v1/dm/list.so?oid="+id),4*1024*1024));
                target.legacy=true;
                target.pages.clear();
            }catch(Exception error){
                if(!current(token))return;
                loaded=Collections.emptyList();
                BlDiagnostics.Entry entry=api.diagnostics.record("兼容弹幕加载",error,"cid="+id);
                problem="弹幕暂不可用："+entry.summary;
            }
        }
        if(!current(token))return;
        target.pages.put(page,loaded);
        while(target.pages.size()>3)target.pages.remove(target.pages.keySet().iterator().next());
        ArrayList<BlDanmakuData.Line> all=new ArrayList<>();
        for(List<BlDanmakuData.Line> segment:target.pages.values())all.addAll(segment);
        BlDanmakuData.sort(all);
        Set<Integer> available=new HashSet<>(target.pages.keySet());
        boolean xml=target.legacy;
        String detail=problem;
        main.post(()->{
            if(!current(token))return;
            pending.remove(page);
            cached=available;
            legacy=xml;
            view.updateLines(all);
            status=!detail.isEmpty()?detail:all.size()+" 条弹幕 · "+(legacy?"兼容模式":"分段加载");
        });
    }

    void close(){
        closed=true;
        generation++;
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        segments=new Segments();
        cached=Collections.emptySet();
        pending.clear();
    }
}

package xiao.bu.channel.bl;

import android.os.SystemClock;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Short-lived page/detail cache shared by foreground navigation and one speculative worker. */
final class BlPgcCatalog {
    private static final long TTL_MS=5*60*1000L;
    private static final class CachedResult {
        final JSONObject value;
        final long expires=SystemClock.elapsedRealtime()+TTL_MS;
        CachedResult(JSONObject value){this.value=value;}
    }

    private final BlApi api;
    private final Map<String,CachedResult> cache=new LinkedHashMap<String,CachedResult>(16,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,CachedResult> entry){return size()>16;}
    };
    private final Map<String,FutureTask<JSONObject>> pending=new HashMap<>();
    private final ThreadPoolExecutor prefetch=new ThreadPoolExecutor(
            1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(1),
            r->new Thread(r,"bl-film-preload"),new ThreadPoolExecutor.DiscardOldestPolicy());

    BlPgcCatalog(BlApi api){this.api=api;}

    JSONObject index(int type,boolean refresh)throws Exception{
        return load("index/"+type,()->api.seasonIndex(1,type),refresh);
    }

    JSONObject detail(long id,boolean refresh)throws Exception{
        return load("season/"+id,()->api.season(id),refresh);
    }

    void warmIndex(int type){warm("index/"+type,()->api.seasonIndex(1,type));}
    void warmDetail(long id){warm("season/"+id,()->api.season(id));}

    private synchronized JSONObject cached(String key){
        CachedResult entry=cache.get(key);
        if(entry==null)return null;
        if(SystemClock.elapsedRealtime()<entry.expires)return entry.value;
        cache.remove(key);
        return null;
    }

    private void warm(String key,Callable<JSONObject> request){
        synchronized(this){
            if(cached(key)!=null||pending.containsKey(key))return;
        }
        prefetch.execute(()->{
            try{load(key,request,false);}
            catch(Exception ignored){/* Foreground navigation can retry. */}
        });
    }

    private JSONObject load(String key,Callable<JSONObject> request,boolean refresh)throws Exception{
        FutureTask<JSONObject> task;
        synchronized(this){
            if(refresh){
                cache.remove(key);
                pending.remove(key);
            }else{
                JSONObject ready=cached(key);
                if(ready!=null)return ready;
            }
            task=pending.get(key);
            if(task==null){
                task=new FutureTask<>(request);
                pending.put(key,task);
            }
        }
        task.run();
        JSONObject result=null;
        try{
            result=task.get();
            return result;
        }catch(ExecutionException failure){
            Throwable cause=failure.getCause();
            if(cause instanceof Exception)throw (Exception)cause;
            if(cause instanceof Error)throw (Error)cause;
            throw failure;
        }finally{
            synchronized(this){
                if(task==pending.get(key)&&task.isDone()){
                    pending.remove(key);
                    if(result!=null)cache.put(key,new CachedResult(result));
                }
            }
        }
    }

    synchronized void clear(){pending.clear();cache.clear();prefetch.getQueue().clear();}
    void close(){prefetch.shutdownNow();clear();}
}

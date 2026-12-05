package xiao.bu.channel.bl;

import android.content.res.Resources;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.*;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.Call;

/** Two bounded decode workers, recycled-view tags and a heap-aware bitmap cache. */
final class BlImages {
    private final BlApi api;private final Handler main=new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(2,2,15,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(64),new ThreadPoolExecutor.DiscardOldestPolicy());
    private volatile LruCache<String,Bitmap> cache;
    private final ClassLoader assets;
    private volatile boolean closed;
    private CoverPage covers=new CoverPage();
    private static final class CoverPage{
        final AtomicBoolean cancelled=new AtomicBoolean();
        final Set<Call> calls=Collections.newSetFromMap(new ConcurrentHashMap<Call,Boolean>());
        void cancel(){cancelled.set(true);for(Call call:calls)call.cancel();}
    }
    BlImages(BlApi api,ClassLoader assets){this.api=api;this.assets=assets;updateCacheLimit();}
    void updateCacheLimit(){
        int configured=api.prefs.getInt("image_cache_mb",0);
        long maximum=Math.min(6L*1024*1024,Runtime.getRuntime().maxMemory()/10);
        int bytes=(int)Math.max(1,configured>0?Math.min(maximum,configured*1024L*1024):maximum);
        LruCache<String,Bitmap> old=cache;
        if(old!=null&&old.maxSize()==bytes)return;
        cache=new LruCache<String,Bitmap>(bytes){protected int sizeOf(String key,Bitmap value){return value.getRowBytes()*value.getHeight();}};
        if(old!=null)old.evictAll();
    }
    int cachedBytes(){return cache.size();}
    void clearCache(){cache.evictAll();}
    void newPage(){covers.cancel();covers=new CoverPage();}
    int coverWidth(){int width=api.prefs.getInt("image_quality",384);return width==256||width==640?width:384;}
    Bitmap asset(String name){Bitmap found=cache.get("asset:"+name);if(found!=null)return found;try(InputStream in=assets.getResourceAsStream("assets/"+name)){if(in==null)return null;BitmapFactory.Options o=new BitmapFactory.Options();o.inPreferredConfig=name.equals("background.png")?Bitmap.Config.RGB_565:Bitmap.Config.ARGB_8888;Bitmap b=BitmapFactory.decodeStream(in,null,o);if(b!=null)cache.put("asset:"+name,b);return b;}catch(Exception e){return null;}}
    void icon(ImageView image,String name){Bitmap bitmap=asset(name+".png");android.graphics.drawable.Drawable drawable=image.getDrawable();if(drawable instanceof android.graphics.drawable.BitmapDrawable&&((android.graphics.drawable.BitmapDrawable)drawable).getBitmap()==bitmap)return;image.setImageBitmap(bitmap);}
    Drawable iconDrawable(Resources resources,String name,int size){
        Bitmap bitmap=asset(name+".png");
        if(bitmap==null)return null;
        BitmapDrawable icon=new BitmapDrawable(resources,bitmap);
        icon.setFilterBitmap(true);
        icon.setBounds(0,0,size,size);
        return icon;
    }
    void load(final ImageView image,String address,final boolean cover){
        if(address==null||address.isEmpty()){image.setTag("");image.setImageBitmap(asset(cover?"default_video.png":"default_avatar.png"));return;}
        if(address.startsWith("//"))address="https:"+address;
        int width=coverWidth();
        if(address.contains("hdslb.com")&&!address.contains("@"))address+=cover?"@"+width+"w_"+(width*9/16)+"h_1c.jpg":"@80w_80h_1c.jpg";
        final String url=address;image.setTag(url);Bitmap found=cache.get(url);if(found!=null){image.setImageBitmap(found);return;}
        image.setImageBitmap(asset(cover?"default_video.png":"default_avatar.png"));
        final CoverPage page=cover?covers:null;
        workers.execute(()->{
            if(obsolete(page))return;
            try{
                Bitmap bitmap=cache.get(url);
                if(bitmap==null){
                    byte[] bytes=page==null?api.bytes(url,3*1024*1024):
                            api.bytes(url,3*1024*1024,page.calls,page.cancelled);
                    if(obsolete(page))return;
                    BitmapFactory.Options options=new BitmapFactory.Options();
                    options.inJustDecodeBounds=true;
                    BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
                    int max=cover?Math.max(384,width):128;
                    options.inSampleSize=1;
                    while(options.outWidth/options.inSampleSize>max*2||options.outHeight/options.inSampleSize>max*2)
                        options.inSampleSize*=2;
                    options.inJustDecodeBounds=false;
                    options.inPreferredConfig=Bitmap.Config.RGB_565;
                    bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
                    if(bitmap!=null&&!closed)cache.put(url,bitmap);
                }
                Bitmap value=bitmap;
                if(value!=null&&!obsolete(page))main.post(()->{
                    if(!obsolete(page)&&url.equals(image.getTag()))image.setImageBitmap(value);
                });
            }catch(Exception ignored){}
        });
    }
    private boolean obsolete(CoverPage page){return closed||(page!=null&&page.cancelled.get());}
    void close(){closed=true;covers.cancel();workers.shutdownNow();main.removeCallbacksAndMessages(null);cache.evictAll();}
}

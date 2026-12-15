package xiao.bu.tv;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.webkit.WebView;

/** Initializes and maintains the legacy WebKit profile in its own process. */
public final class LegacyWebCacheService extends Service {
    static final String WARM_UP = "xiao.bu.tv.WARM_UP_LEGACY_WEB";

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        boolean warmUp = intent != null && WARM_UP.equals(intent.getAction());
        WebView cleaner = null;
        String failure=null;
        try {
            cleaner = WebViewAvailability.create(() -> new WebView(this));
            if (!warmUp) {
                cleaner.clearCache(true);
                if (intent != null && !intent.getBooleanExtra("resourcesOnly", false)) {
                    cleaner.clearFormData();
                    android.webkit.WebStorage.getInstance().deleteAllData();
                    SharedWebProfile.invalidateWebViewStorage(this);
                }
            }
        } catch (RuntimeException error) {
            xiao.bu.tv.AppLog.w("LegacyWebGuard", warmUp ? "Browser warm-up unavailable" : "Unable to clear browser cache", error);
            failure=error.getMessage()==null?"无法启动网页清理组件":error.getMessage();
        } finally {
            try { if (cleaner != null) cleaner.destroy(); }
            catch (RuntimeException error) { if(failure==null)failure="网页清理组件关闭失败"; }
            android.os.ResultReceiver receiver=intent==null?null:intent.getParcelableExtra("result");
            if(receiver!=null){android.os.Bundle data=new android.os.Bundle();data.putString("error",failure);receiver.send(failure==null?0:1,data);}
            stopSelf(id);
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}

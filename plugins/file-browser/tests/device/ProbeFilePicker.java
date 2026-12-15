package xiao.bu.tv;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.webkit.ValueCallback;

/** Exposes the actual nTv picker to the isolated device test Activity. */
public final class ProbeFilePicker {
    private final ChannelFilePicker picker=new ChannelFilePicker();

    public void open(Activity activity,ValueCallback<Uri[]> callback,String type,boolean multiple){
        picker.open(activity,callback,type,multiple);
    }

    public boolean result(int request,int result,Intent data){
        return picker.result(request,result,data);
    }
}

package xiao.bu.filebrowserprobe;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.ValueCallback;
import xiao.bu.tv.ProbeFilePicker;

/** Isolated test window; never shipped in the channel plugin. */
public final class ProbeActivity extends Activity {
    View pluginView;
    private final ProbeFilePicker picker=new ProbeFilePicker();
    volatile int pickerResult=-1;

    void openFiles(ValueCallback<Uri[]> callback,String type,boolean multiple){
        picker.open(this,files->{
            pickerResult=files==null||files.length==0?0:1;
            callback.onReceiveValue(files);
        },type,multiple);
    }

    @Override protected void onActivityResult(int request,int result,Intent data){
        if(!picker.result(request,result,data))super.onActivityResult(request,result,data);
    }

    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        // The TV host forwards these keys directly, without window-level focus search.
        int key = event.getKeyCode();
        if (pluginView != null && (key >= KeyEvent.KEYCODE_DPAD_UP && key <= KeyEvent.KEYCODE_DPAD_CENTER
                || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_BACK)) {
            pluginView.dispatchKeyEvent(event);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
}

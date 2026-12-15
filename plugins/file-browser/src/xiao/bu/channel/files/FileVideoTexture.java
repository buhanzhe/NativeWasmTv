package xiao.bu.channel.files;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.os.Build;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;

/** Video output for Android 7 windows affected by the SurfaceView visibility race. */
final class FileVideoTexture extends TextureView implements TextureView.SurfaceTextureListener {
    private final Matrix fit = new Matrix();
    private final Runnable onError;
    private MediaPlayer player;
    private Surface output;
    private boolean prepareRequested;
    private int videoWidth, videoHeight;

    static boolean preferred(View window) {
        return Build.VERSION.SDK_INT >= 24 && Build.VERSION.SDK_INT <= 25
                && window.isHardwareAccelerated();
    }

    FileVideoTexture(Context context, MediaPlayer player, Runnable onError) {
        super(context);
        this.player = player;
        this.onError = onError;
        setOpaque(false);
        setSurfaceTextureListener(this);
    }

    void setVideoSize(int width, int height) {
        videoWidth = width;
        videoHeight = height;
        fitVideo();
    }

    private void fitVideo() {
        int width = getWidth(), height = getHeight();
        if (width == 0 || height == 0 || videoWidth <= 0 || videoHeight <= 0) return;
        float scale = Math.min((float) width / videoWidth, (float) height / videoHeight);
        fit.setScale(scale * videoWidth / width, scale * videoHeight / height, width / 2f, height / 2f);
        setTransform(fit);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        output = new Surface(texture);
        setOutput(output);
        fitVideo();
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
        fitVideo();
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        setOutput(null);
        releaseSurface();
        return true;
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) { }

    private void setOutput(Surface surface) {
        if (player == null) return;
        try {
            player.setSurface(surface);
            if (!prepareRequested && surface != null) {
                player.prepareAsync();
                prepareRequested = true;
            }
        } catch (RuntimeException error) {
            // Detaching the playback view during TextureView's own callback can re-enter layout.
            post(onError);
        }
    }

    void releaseOutput() {
        player = null;
        setSurfaceTextureListener(null);
        releaseSurface();
    }

    private void releaseSurface() {
        if (output == null) return;
        output.release();
        output = null;
    }
}

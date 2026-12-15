package xiao.bu.channel.files;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;

final class MediaPreview {
    private static final int THUMBNAIL_EDGE = 320;
    private static final int REMOTE_IMAGE_LIMIT = 20 * 1024 * 1024;
    private static final int LEGACY_REMOTE_VIDEO_LIMIT = 3 * 1024 * 1024;
    private MediaPreview() {}

    static Bitmap thumbnail(Context context, BrowserEntry entry, SmbSession smb) throws IOException {
        if (entry.type == BrowserEntry.Type.IMAGE) return picture(context, entry, smb, THUMBNAIL_EDGE);
        if (entry.kind == 2) return smbVideoFrame(context, smb.source(entry.location));
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            if (entry.kind == 0) retriever.setDataSource(entry.location);
            else retriever.setDataSource(context, Uri.parse(entry.location));
            return frame(retriever);
        } finally { retriever.release(); }
    }

    static Bitmap picture(Context context, BrowserEntry entry, SmbSession smb, int maxEdge) throws IOException {
        if (entry.kind == 2 && Build.VERSION.SDK_INT < 21) {
            // KitKat's native decoder can crash when an interrupted SMB read throws back through JNI.
            File staged = stageSmb(context, smb.source(entry.location), REMOTE_IMAGE_LIMIT);
            if (staged == null) return null;
            try { return decodePicture(context, entry, smb, maxEdge, staged); }
            finally { staged.delete(); }
        }
        return decodePicture(context, entry, smb, maxEdge, null);
    }

    private static Bitmap decodePicture(Context context, BrowserEntry entry, SmbSession smb,
                                        int maxEdge, File staged) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        decode(context, entry, smb, staged, options);
        int longest = Math.max(options.outWidth, options.outHeight);
        if (longest <= 0) return null;
        options.inSampleSize = 1;
        while (longest / options.inSampleSize > maxEdge * 3 / 2) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap image = decode(context, entry, smb, staged, options);
        if (image == null) return null;
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        if ("image/jpeg".equals(options.outMimeType)) {
            try {
                if (staged != null) orientation = orientation(new ExifInterface(staged.getPath()));
                else if (entry.kind == 0) orientation = orientation(new ExifInterface(entry.location));
                else if (Build.VERSION.SDK_INT >= 24) {
                    try (InputStream in = imageStream(context, entry, smb)) {
                        orientation = ModernStorage.imageOrientation(in);
                    }
                }
            } catch (IOException | RuntimeException ignored) { /* The bitmap is still usable. */ }
        }
        return resize(image, maxEdge, orientation);
    }

    private static Bitmap decode(Context context, BrowserEntry entry, SmbSession smb, File staged,
                                 BitmapFactory.Options options) throws IOException {
        if (staged != null) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("预览已取消");
            return BitmapFactory.decodeFile(staged.getPath(), options);
        }
        try (InputStream in = imageStream(context, entry, smb)) {
            return BitmapFactory.decodeStream(in, null, options);
        }
    }

    static int orientation(ExifInterface metadata) {
        return metadata.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
    }

    private static InputStream imageStream(Context context, BrowserEntry entry, SmbSession smb) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("预览已取消");
        if (entry.kind == 2) {
            MediaProxy.Reader reader = smb.source(entry.location).open();
            return new InputStream() {
                private int available = REMOTE_IMAGE_LIMIT;
                private final byte[] single = new byte[1];
                private byte[] chunk;
                @Override public int read() throws IOException {
                    return read(single, 0, 1) <= 0 ? -1 : single[0] & 255;
                }
                @Override public int read(byte[] bytes, int offset, int count) throws IOException {
                    if (count == 0) return 0;
                    if (Thread.currentThread().isInterrupted() || available <= 0) throw new IOException("图片读取已停止");
                    count = Math.min(Math.min(count, available), 64 * 1024);
                    if (offset != 0 && (chunk == null || chunk.length < count)) chunk = new byte[count];
                    int got = reader.read(offset == 0 ? bytes : chunk, count);
                    if (got > 0) {
                        available -= got;
                        if (offset != 0) System.arraycopy(chunk, 0, bytes, offset, got);
                    }
                    return got;
                }
                @Override public void close() throws IOException { reader.close(); }
            };
        }
        if (entry.kind == 0) return new java.io.FileInputStream(entry.location);
        Uri uri = Uri.parse(entry.location);
        if ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) {
            URLConnection connection = new URL(entry.location).openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            return connection.getInputStream();
        }
        InputStream in = context.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("无法打开图片");
        return in;
    }

    private static Bitmap smbVideoFrame(Context context, MediaProxy.Source source) throws IOException {
        if (Build.VERSION.SDK_INT >= 23) return ModernStorage.remoteFrame(source);
        // Older retrievers need a seekable file descriptor. Stage only small clips.
        File file = stageSmb(context, source, LEGACY_REMOTE_VIDEO_LIMIT);
        if (file == null) return null;
        try {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(file.getAbsolutePath());
                return frame(retriever);
            } finally { retriever.release(); }
        } finally { file.delete(); }
    }

    private static File stageSmb(Context context, MediaProxy.Source source, int limit) throws IOException {
        File file = null;
        boolean complete = false;
        try {
            try (MediaProxy.Reader reader = source.open()) {
                long length = reader.length();
                if (length <= 0 || length > limit) return null;
                file = File.createTempFile("file-preview-", ".tmp", context.getCacheDir());
                try (FileOutputStream out = new FileOutputStream(file)) {
                    byte[] buffer = new byte[32768];
                    while (length > 0) {
                        if (Thread.currentThread().isInterrupted()) return null;
                        int count = reader.read(buffer, (int)Math.min(buffer.length, length));
                        if (count <= 0) throw new IOException("预览读取中断");
                        out.write(buffer, 0, count);
                        length -= count;
                    }
                }
            }
            complete = true;
            return file;
        } finally {
            if (!complete && file != null) file.delete();
        }
    }

    static Bitmap frame(MediaMetadataRetriever retriever) {
        long duration = number(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
        long at = Math.min(1200, duration / 5) * 1000L;
        if (Build.VERSION.SDK_INT >= 27) return ModernStorage.scaledFrame(retriever, at, THUMBNAIL_EDGE);
        long width = number(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
        long height = number(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
        if (width * height > 4096L * 2160) return null;
        Bitmap frame = retriever.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        return frame == null ? null : resize(frame, THUMBNAIL_EDGE, ExifInterface.ORIENTATION_NORMAL);
    }

    private static long number(String value) {
        try { return Long.parseLong(value); } catch (NumberFormatException invalid) { return 0; }
    }

    private static Bitmap resize(Bitmap image, int maxEdge, int orientation) {
        Matrix transform = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: transform.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: transform.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: transform.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: transform.setRotate(90); transform.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: transform.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: transform.setRotate(-90); transform.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: transform.setRotate(-90); break;
            default: break;
        }
        float scale = Math.min(1, maxEdge / (float)Math.max(image.getWidth(), image.getHeight()));
        transform.postScale(scale, scale);
        if (transform.isIdentity()) return image;
        Bitmap result = Bitmap.createBitmap(image, 0, 0, image.getWidth(), image.getHeight(), transform, true);
        if (result != image) image.recycle();
        return result;
    }
}

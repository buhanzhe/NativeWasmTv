package xiao.bu.channel.files;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.ExifInterface;
import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;

/** Isolated from the API-15 entry point; call only after the relevant SDK check. */
final class ModernStorage {
    static File[] externalDirs(Context context) { return context.getExternalFilesDirs(null); } // API 19
    static int imageOrientation(InputStream input) throws IOException { // API 24
        return MediaPreview.orientation(new ExifInterface(input));
    }
    static Bitmap scaledFrame(MediaMetadataRetriever retriever, long at, int edge) { // API 27
        return retriever.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, edge, edge);
    }
    static Bitmap remoteFrame(MediaProxy.Source source) throws IOException { // API 23
        // MediaDataSource can seek to the MP4 index without downloading the whole video.
        final Thread owner = Thread.currentThread();
        try (MediaProxy.Reader input = source.open()) {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            long length = input.length();
            try {
                retriever.setDataSource(new MediaDataSource() {
                    private int budget = 8 * 1024 * 1024;
                    private byte[] scratch = new byte[0];
                    @Override public synchronized int readAt(long offset, byte[] buffer, int start, int size) throws IOException {
                        if (size == 0) return 0;
                        if (offset >= length) return -1;
                        if (owner.isInterrupted() || budget <= 0) throw new IOException("视频预览读取已停止");
                        int count = Math.min(Math.min(size, budget), 64 * 1024);
                        if (start != 0 && scratch.length < count) scratch = new byte[count];
                        input.seek(offset);
                        int got = input.read(start == 0 ? buffer : scratch, count);
                        if (got > 0) {
                            budget -= got;
                            if (start != 0) System.arraycopy(scratch, 0, buffer, start, got);
                        }
                        return got;
                    }
                    @Override public long getSize() { return length; }
                    @Override public void close() { /* The enclosing block owns the SMB handle. */ }
                });
                return MediaPreview.frame(retriever);
            } finally { retriever.release(); }
        }
    }
    static List<BrowserEntry> documents(Context context, Uri tree) throws IOException { // API 21
        List<BrowserEntry> result = new ArrayList<>();
        String id = DocumentsContract.isDocumentUri(context, tree) ? DocumentsContract.getDocumentId(tree) : DocumentsContract.getTreeDocumentId(tree);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
        try (Cursor cursor = context.getContentResolver().query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (cursor == null) throw new IOException("目录不可读");
            while (cursor.moveToNext()) {
                String name = cursor.getString(1), mime = cursor.getString(2);
                boolean dir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                if (dir || BrowserEntry.classify(name, mime) != BrowserEntry.Type.UNKNOWN)
                    result.add(new BrowserEntry(name, DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)).toString(), dir, 1, mime));
            }
        }
        return result;
    }
}

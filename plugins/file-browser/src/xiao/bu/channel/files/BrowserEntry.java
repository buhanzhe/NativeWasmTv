package xiao.bu.channel.files;

import java.util.Locale;
import java.util.regex.Pattern;

final class BrowserEntry implements Comparable<BrowserEntry> {
    enum Type {
        FOLDER("文件夹", 0), IMAGE("图片", 4), MUSIC("音乐", 5), VIDEO("视频", 3), UNKNOWN("文件", 0);
        final String label;
        final int icon;
        Type(String label, int icon) { this.label = label; this.icon = icon; }
    }
    private static final Pattern VIDEO = Pattern.compile("\\.(mp4|mkv|avi|mov|wmv|flv|webm|m4v|ts|m2ts|mts|mpg|mpeg|vob|3gp|rm|rmvb|asf|divx|ogv|f4v)$");
    private static final Pattern IMAGE = Pattern.compile("\\.(jpg|jpeg|png|webp|gif|bmp|heic|heif|avif)$");
    private static final Pattern MUSIC = Pattern.compile("\\.(mp3|m4a|aac|flac|wav|ogg|oga|opus|wma|ape|alac|ac3|eac3|amr|mid|midi|aiff|aif|mka)$");
    final String name, location;
    final boolean directory;
    final int kind; // 0 filesystem, 1 SAF document, 2 SMB
    final Type type;
    BrowserEntry(String name, String location, boolean directory, int kind) {
        this(name, location, directory, kind, null);
    }
    BrowserEntry(String name, String location, boolean directory, int kind, String mime) {
        this.name = name; this.location = location; this.directory = directory; this.kind = kind;
        type = directory ? Type.FOLDER : classify(name, mime);
    }
    static Type classify(String name, String mime) {
        if (mime != null) {
            if (mime.startsWith("image/")) return Type.IMAGE;
            if (mime.startsWith("audio/")) return Type.MUSIC;
            if (mime.startsWith("video/")) return Type.VIDEO;
        }
        String lower = name == null ? "" : name.toLowerCase(Locale.US);
        if (IMAGE.matcher(lower).find()) return Type.IMAGE;
        if (MUSIC.matcher(lower).find()) return Type.MUSIC;
        if (VIDEO.matcher(lower).find()) return Type.VIDEO;
        return Type.UNKNOWN;
    }
    static boolean video(String name) {
        return classify(name, null) == Type.VIDEO;
    }
    public int compareTo(BrowserEntry other) {
        if (directory != other.directory) return directory ? -1 : 1;
        return name.compareToIgnoreCase(other.name);
    }
    public String toString() { return "[" + type.label + "]  " + name; }
}

package xiao.bu.tv;

import android.util.Xml;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

/** Exposes unencrypted DASH VOD as fragmented-MP4 HLS for the legacy IJK player. */
final class LegacyDashHls {
    static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    private static final int MAX_SEGMENTS = 12000;
    static final int MAX_INDEX_BYTES = 256 * 1024;
    private static final Pattern DURATION = Pattern.compile(
            "P(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+(?:\\.\\d+)?)S)?)?");
    private static final Pattern TEMPLATE = Pattern.compile(
            "\\$\\$|\\$(RepresentationID|Bandwidth|Number|Time)(?:%0([1-9]|1[0-9])d)?\\$");

    interface MediaUrl { String wrap(String source); }
    interface IndexReader { byte[] read(String source, long start, long end) throws IOException; }

    static final class Presentation {
        final String master;
        final String video;
        final String audio;

        Presentation(String master, String video, String audio) {
            this.master = master;
            this.video = video;
            this.audio = audio;
        }
    }

    private LegacyDashHls() { }

    static boolean isManifestUrl(String value) {
        HttpUrl url = value == null ? null : HttpUrl.parse(value);
        return url != null && (url.encodedPath().toLowerCase(Locale.US).endsWith(".mpd")
                || "mpd".equalsIgnoreCase(url.queryParameter("type"))
                || "mpd".equalsIgnoreCase(url.queryParameter("format")) || "ntv-dash".equals(url.fragment()));
    }

    static Presentation parse(byte[] body, String url, MediaUrl mediaUrl, IndexReader indexReader) throws IOException {
        Node mpd = readManifest(body);
        if (!"MPD".equals(mpd.name) || !"static".equals(mpd.get("type", "static")))
            throw new IOException("旧设备仅支持点播 DASH 清单");
        List<Node> periods = mpd.children("Period");
        if (periods.size() != 1) throw new IOException("旧设备需要单个 Period 的 DASH 点播清单");
        Node period = periods.get(0);
        double duration = seconds(period.get("duration", mpd.get("mediaPresentationDuration", "")));
        String base = baseUrl(baseUrl(url, mpd), period);
        Track video = null, audio = null;
        boolean audioAdvertised = false;
        for (Node adaptation : period.children("AdaptationSet")) {
            String adaptationBase = baseUrl(base, adaptation);
            for (Node representation : adaptation.children("Representation")) {
                Track track = new Track(representation, adaptation, period, baseUrl(adaptationBase, representation));
                String type = track.value("contentType", track.value("mimeType", ""));
                String codecs = track.value("codecs", "").toLowerCase(Locale.US);
                boolean isAudio = type.startsWith("audio") || codecs.startsWith("mp4a");
                audioAdvertised |= isAudio;
                if (representation.child("ContentProtection") != null || adaptation.child("ContentProtection") != null)
                    continue;
                if (isAudio && codecs.startsWith("mp4a") && (audio == null || track.bandwidth() > audio.bandwidth()))
                    audio = track;
                if ((type.startsWith("video") || codecs.startsWith("avc")) && codecs.startsWith("avc")
                        && (video == null || track.legacyVideoScore() < video.legacyVideoScore())) video = track;
            }
        }
        if (video == null || audioAdvertised && audio == null)
            throw new IOException("DASH 清单缺少可以在旧设备播放的 H.264 / AAC 轨道");

        String videoPlaylist = playlist(video, duration, mediaUrl, indexReader);
        String audioPlaylist = audio == null ? null : playlist(audio, duration, mediaUrl, indexReader);
        StringBuilder master = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n");
        if (audio != null) master.append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"AAC\","
                + "DEFAULT=YES,AUTOSELECT=YES,URI=\"audio.m3u8\"\n");
        master.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(video.bandwidth() + (audio == null ? 0 : audio.bandwidth()));
        if (audio != null) master.append(",AUDIO=\"audio\"");
        master.append("\nvideo.m3u8\n");
        return new Presentation(master.toString(), videoPlaylist, audioPlaylist);
    }

    private static String playlist(Track track, double duration, MediaUrl mediaUrl, IndexReader indexReader) throws IOException {
        List<Node> templates = track.levels("SegmentTemplate");
        List<Node> lists = track.levels("SegmentList");
        List<Segment> segments = new ArrayList<>();
        Segment initialization = null;
        if (!templates.isEmpty()) {
            String init = value(templates, "initialization", "");
            if (!init.isEmpty()) initialization = segment(track, expand(init, track, 0, 0), "", 0);
            String media = value(templates, "media", "");
            if (media.isEmpty()) throw new IOException("DASH 分片模板缺少媒体地址");
            long scale = positive(value(templates, "timescale", "1"));
            long number = nonnegative(value(templates, "startNumber", "1"));
            List<Span> timeline = timeline(templates, duration, scale);
            for (Span span : timeline) {
                segments.add(segment(track, expand(media, track, number++, span.time), "", (double) span.length / scale));
            }
        } else if (!lists.isEmpty()) {
            Node init = child(lists, "Initialization");
            if (init != null) initialization = segment(track, init.get("sourceURL", ""), init.get("range", ""), 0);
            long scale = positive(value(lists, "timescale", "1"));
            List<Node> items = new ArrayList<>();
            for (Node list : lists) {
                items = list.children("SegmentURL");
                if (!items.isEmpty()) break;
            }
            if (items.isEmpty() || items.size() > MAX_SEGMENTS) throw new IOException("DASH SegmentList 分片数无效");
            List<Span> timeline = child(lists, "SegmentTimeline") == null ? new ArrayList<>() : timeline(lists, duration, scale);
            double declared = number(value(lists, "duration", "0")) / (double) scale;
            for (int index = 0; index < items.size(); index++) {
                Node item = items.get(index);
                double length = index < timeline.size() ? (double) timeline.get(index).length / scale
                        : declared > 0 ? declared : duration / items.size();
                segments.add(segment(track, item.get("media", ""), item.get("mediaRange", ""), length));
            }
        } else {
            List<Node> bases = track.levels("SegmentBase");
            String range = value(bases, "indexRange", "");
            if (range.isEmpty()) {
                segments.add(segment(track, "", "", duration));
            } else {
                long[] index = range(range);
                if (index[1] - index[0] >= MAX_INDEX_BYTES) throw new IOException("DASH 分片索引过大");
                Node init = child(bases, "Initialization");
                if (init != null) initialization = segment(track, init.get("sourceURL", ""), init.get("range", ""), 0);
                else if (index[0] > 0) initialization = segment(track, "", "0-" + (index[0] - 1), 0);
                segments = segmentIndex(track, indexReader.read(track.base, index[0], index[1]), index[0]);
            }
        }
        if (segments.isEmpty()) throw new IOException("DASH 清单没有可播放的分片");
        int target = 1;
        for (Segment segment : segments) {
            if (segment.seconds <= 0.0) throw new IOException("DASH 清单缺少分片时长");
            target = Math.max(target, (int) Math.ceil(segment.seconds));
        }
        StringBuilder result = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-PLAYLIST-TYPE:VOD\n"
                + "#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-TARGETDURATION:").append(target).append('\n');
        if (initialization != null) {
            result.append("#EXT-X-MAP:URI=\"").append(mediaUrl.wrap(initialization.url)).append('"');
            if (!initialization.range.isEmpty()) result.append(",BYTERANGE=\"").append(initialization.range).append('"');
            result.append('\n');
        }
        for (Segment segment : segments) {
            result.append("#EXTINF:").append(segment.seconds).append(",\n");
            if (!segment.range.isEmpty()) result.append("#EXT-X-BYTERANGE:").append(segment.range).append('\n');
            result.append(mediaUrl.wrap(segment.url)).append('\n');
        }
        return result.append("#EXT-X-ENDLIST\n").toString();
    }

    private static List<Span> timeline(List<Node> levels, double duration, long scale) throws IOException {
        List<Span> result = new ArrayList<>();
        Node timeline = child(levels, "SegmentTimeline");
        long end = (long) Math.ceil(duration * scale);
        if (timeline == null) {
            long length = positive(value(levels, "duration", "0"));
            if (end <= 0) throw new IOException("DASH 模板缺少点播时长");
            appendSpans(result, 0, length, end, true);
            return result;
        }
        List<Node> spans = timeline.children("S");
        long time = 0;
        for (int index = 0; index < spans.size(); index++) {
            Node entry = spans.get(index);
            time = nonnegative(entry.get("t", Long.toString(time)));
            long length = positive(entry.get("d", "0"));
            long repeats = number(entry.get("r", "0"));
            if (repeats < 0) {
                long until = index + 1 < spans.size() ? nonnegative(spans.get(index + 1).get("t", "0")) : end;
                time = appendSpans(result, time, length, until, false);
            } else {
                if (repeats >= MAX_SEGMENTS - result.size() || length > (Long.MAX_VALUE - time) / (repeats + 1))
                    throw new IOException("DASH 分片时间轴超出范围");
                time = appendSpans(result, time, length, time + length * (repeats + 1), false);
            }
        }
        return result;
    }

    private static long appendSpans(List<Span> spans, long time, long length, long end, boolean trimEnd) throws IOException {
        if (end <= time) throw new IOException("DASH 分片时间轴缺少结束位置");
        while (time < end) {
            if (spans.size() >= MAX_SEGMENTS || length > Long.MAX_VALUE - time)
                throw new IOException("DASH 分片时间轴超出范围");
            spans.add(new Span(time, trimEnd ? Math.min(length, end - time) : length));
            time += length;
        }
        return time;
    }

    private static String expand(String template, Track track, long number, long time) throws IOException {
        Matcher matcher = TEMPLATE.matcher(template);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String label = matcher.group(1);
            String replacement;
            if (label == null) replacement = "$";
            else if ("RepresentationID".equals(label)) replacement = track.value("id", "");
            else {
                long numeric = "Number".equals(label) ? number : "Time".equals(label) ? time : track.bandwidth();
                String width = matcher.group(2);
                replacement = width == null ? Long.toString(numeric) : String.format(Locale.US, "%0" + width + "d", numeric);
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static Segment segment(Track track, String path, String range, double seconds) throws IOException {
        String length = "";
        if (!range.isEmpty()) {
            long[] positions = range(range);
            length = (positions[1] - positions[0] + 1) + "@" + positions[0];
        }
        return new Segment(resolve(track.base, path), length, seconds);
    }

    private static long[] range(String range) throws IOException {
        String[] positions = range.split("-", -1);
        if (positions.length != 2) throw new IOException("DASH 分片字节范围无效");
        long start = nonnegative(positions[0]), end = nonnegative(positions[1]);
        if (end < start || end == Long.MAX_VALUE) throw new IOException("DASH 分片字节范围无效");
        return new long[]{start, end};
    }

    private static List<Segment> segmentIndex(Track track, byte[] data, long indexOffset) throws IOException {
        ByteBuffer input = ByteBuffer.wrap(data);
        while (input.remaining() >= 8) {
            int start = input.position();
            long size = unsigned(input.getInt());
            int type = input.getInt();
            if (size == 1 && input.remaining() >= 8) size = input.getLong();
            if (size < input.position() - start || size > input.limit() - start) break;
            int end = start + (int) size;
            if (type == 0x73696478) { // sidx
                input.limit(end);
                return readIndex(track.base, input, indexOffset + end);
            }
            input.position(end);
        }
        throw new IOException("DASH SegmentBase 未返回 sidx 分片索引");
    }

    private static List<Segment> readIndex(String url, ByteBuffer input, long end) throws IOException {
        if (input.remaining() < 24 || end < 0) throw new IOException("DASH 分片索引格式错误");
        int version = input.getInt() >>> 24;
        input.getInt(); // reference_ID
        long scale = unsigned(input.getInt());
        if (version > 1 || version == 1 && input.remaining() < 20 || scale == 0)
            throw new IOException("DASH 分片索引格式错误");
        long offset;
        if (version == 0) {
            input.getInt(); // earliest_presentation_time
            offset = unsigned(input.getInt());
        } else {
            input.getLong();
            offset = input.getLong();
        }
        input.getShort();
        int count = input.getShort() & 0xffff;
        if (offset < 0 || offset > Long.MAX_VALUE - end || count == 0
                || count > MAX_SEGMENTS || input.remaining() < count * 12)
            throw new IOException("DASH 分片索引超出范围");
        long start = end + offset;
        List<Segment> segments = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            int size = input.getInt();
            long ticks = unsigned(input.getInt());
            input.getInt(); // SAP flags
            if (size <= 0 || ticks == 0 || start > Long.MAX_VALUE - size)
                throw new IOException("DASH 分片索引包含不支持的引用");
            segments.add(new Segment(url, size + "@" + start, (double) ticks / scale));
            start += size;
        }
        return segments;
    }

    private static long unsigned(int value) { return value & 0xffffffffL; }

    private static String baseUrl(String parent, Node node) throws IOException {
        Node base = node.child("BaseURL");
        return base == null ? parent : resolve(parent, base.text.toString().trim());
    }

    private static String resolve(String parent, String path) throws IOException {
        HttpUrl base = HttpUrl.parse(parent);
        HttpUrl url = base == null ? null : base.resolve(path);
        if (url == null || !url.username().isEmpty() || !url.password().isEmpty())
            throw new IOException("DASH 分片地址无效");
        return url.toString();
    }

    private static double seconds(String value) throws IOException {
        if (value.isEmpty()) return 0;
        Matcher match = DURATION.matcher(value);
        if (!match.matches()) throw new IOException("DASH 点播时长无效");
        return part(match, 1) * 86400 + part(match, 2) * 3600 + part(match, 3) * 60 + part(match, 4);
    }

    private static double part(Matcher match, int index) {
        return match.group(index) == null ? 0 : Double.parseDouble(match.group(index));
    }

    private static long number(String value) throws IOException {
        try { return Long.parseLong(value); }
        catch (NumberFormatException error) { throw new IOException("DASH 数值无效", error); }
    }

    private static long nonnegative(String value) throws IOException {
        long result = number(value);
        if (result < 0) throw new IOException("DASH 数值必须大于或等于零");
        return result;
    }

    private static long positive(String value) throws IOException {
        long result = nonnegative(value);
        if (result == 0) throw new IOException("DASH 分片时长或时间单位无效");
        return result;
    }

    private static Node child(List<Node> levels, String name) {
        for (Node level : levels) {
            Node found = level.child(name);
            if (found != null) return found;
        }
        return null;
    }

    private static String value(List<Node> levels, String key, String fallback) {
        for (Node level : levels) {
            String found = level.attributes.get(key);
            if (found != null && !found.isEmpty()) return found;
        }
        return fallback;
    }

    private static Node readManifest(byte[] body) throws IOException {
        if (body.length > MAX_MANIFEST_BYTES) throw new IOException("DASH 清单过大");
        XmlPullParser parser = Xml.newPullParser();
        List<Node> stack = new ArrayList<>();
        Node root = null;
        int nodes = 0;
        try {
            parser.setInput(new ByteArrayInputStream(body), null);
            for (int event = parser.nextToken(); event != XmlPullParser.END_DOCUMENT; event = parser.nextToken()) {
                if (event == XmlPullParser.DOCDECL)
                    throw new IOException("DASH 清单包含不支持的 XML 声明");
                if (event == XmlPullParser.START_TAG) {
                    if (++nodes > 32000 || stack.size() > 24) throw new IOException("DASH 清单结构超出限制");
                    Node node = new Node(parser.getName());
                    for (int index = 0; index < parser.getAttributeCount(); index++)
                        node.attributes.put(parser.getAttributeName(index), parser.getAttributeValue(index));
                    if (stack.isEmpty()) root = node;
                    else stack.get(stack.size() - 1).children.add(node);
                    stack.add(node);
                } else if (event == XmlPullParser.END_TAG) stack.remove(stack.size() - 1);
                else if ((event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT
                        || event == XmlPullParser.ENTITY_REF) && !stack.isEmpty()) {
                    Node node = stack.get(stack.size() - 1);
                    if ("BaseURL".equals(node.name) && parser.getText() != null) node.text.append(parser.getText());
                }
            }
        } catch (XmlPullParserException error) {
            throw new IOException("DASH 清单 XML 无效", error);
        }
        if (root == null) throw new IOException("DASH 清单为空");
        return root;
    }

    private static final class Node {
        final String name;
        final Map<String, String> attributes = new HashMap<>();
        final List<Node> children = new ArrayList<>();
        final StringBuilder text = new StringBuilder();

        Node(String name) { this.name = name; }
        String get(String key, String fallback) {
            String attribute = attributes.get(key);
            return attribute == null || attribute.isEmpty() ? fallback : attribute;
        }
        Node child(String name) {
            for (Node node : children) if (name.equals(node.name)) return node;
            return null;
        }
        List<Node> children(String name) {
            List<Node> matches = new ArrayList<>();
            for (Node node : children) if (name.equals(node.name)) matches.add(node);
            return matches;
        }
    }

    private static final class Track {
        final Node[] parents;
        final String base;

        Track(Node representation, Node adaptation, Node period, String base) {
            parents = new Node[]{representation, adaptation, period};
            this.base = base;
        }
        String value(String key, String fallback) {
            for (Node parent : parents) {
                String value = parent.get(key, "");
                if (!value.isEmpty()) return value;
            }
            return fallback;
        }
        List<Node> levels(String name) {
            List<Node> levels = new ArrayList<>(3);
            for (Node parent : parents) {
                Node level = parent.child(name);
                if (level != null) levels.add(level);
            }
            return levels;
        }
        long bandwidth() throws IOException { return Math.min(100000000L, positive(value("bandwidth", "100000"))); }
        long legacyVideoScore() throws IOException {
            long height = Math.min(10000L, positive(value("height", "480")));
            return height <= 480 ? 480 - height : 1000 + height;
        }
    }

    private static final class Segment {
        final String url;
        final String range;
        final double seconds;
        Segment(String url, String range, double seconds) { this.url = url; this.range = range; this.seconds = seconds; }
    }

    private static final class Span {
        final long time;
        final long length;
        Span(long time, long length) { this.time = time; this.length = length; }
    }
}

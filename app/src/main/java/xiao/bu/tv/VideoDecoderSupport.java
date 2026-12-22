package xiao.bu.tv;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/** null is unknown; only an enumerated, absent MIME is a confirmed missing decoder. */
final class VideoDecoderSupport {
    private static final ConcurrentHashMap<String,Boolean> cache=new ConcurrentHashMap<>();
    static Boolean hasDecoder(String mime){
        if(Build.VERSION.SDK_INT<16)return null;
        Boolean saved=cache.get(mime);if(saved!=null)return saved;
        try{
            for(int i=0;i<MediaCodecList.getCodecCount();i++){
                MediaCodecInfo codec=MediaCodecList.getCodecInfoAt(i);
                if(codec.isEncoder())continue;
                for(String type:codec.getSupportedTypes())if(mime.equalsIgnoreCase(type)){
                    cache.put(mime,true);return true;
                }
            }
            cache.put(mime,false);return false;
        }catch(RuntimeException|LinkageError unavailable){return null;}
    }

    // IJK 0.8.8 ranks every non-OMX codec below its selection threshold.
    // Only Android 10+ can explicitly confirm that a Codec2 decoder is hardware.
    static String findHevcCodec2(int profile, int width, int height) {
        if (Build.VERSION.SDK_INT < 29 || profile > 2) return null;
        try {
            return Codec2.findHevc(profile, width, height);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static final class Codec2 {
        static String findHevc(int profile, int width, int height) {
            MediaCodecList regular = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : regular.getCodecInfos()) {
                try {
                    String name = info.getName().toLowerCase(Locale.US);
                    if (!name.startsWith("c2.") || name.startsWith("c2.android.")
                            || name.startsWith("c2.google.") || name.contains(".secure")
                            || info.isEncoder() || info.isSoftwareOnly() || !info.isHardwareAccelerated())
                        continue;
                    for (String type : info.getSupportedTypes()) {
                        if (!"video/hevc".equalsIgnoreCase(type)) continue;
                        MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(type);
                        if (caps.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback)
                                || caps.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_TunneledPlayback))
                            continue;
                        if (width > 0 && height > 0
                                && !caps.getVideoCapabilities().isSizeSupported(width, height)) continue;
                        // IJK passes FFmpeg HEVC profiles (1 = Main, 2 = Main 10).
                        if (profile <= 0) return info.getName();
                        for (MediaCodecInfo.CodecProfileLevel level : caps.profileLevels) {
                            if ((profile == 1 && level.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
                                    || TenBitVideoSupport.matchesProfile("video/hevc", "", level.profile))
                                return info.getName();
                        }
                    }
                } catch (RuntimeException invalidCodec) {
                    // Other vendors' codec entries can still be usable.
                }
            }
            return null;
        }
    }

    static String mime(String codecs){
        String value=codecs==null?"":codecs.toLowerCase(java.util.Locale.US);
        if(value.contains("hvc1")||value.contains("hev1")||value.contains("hevc")||value.contains("h265"))return "video/hevc";
        if(value.contains("avc1")||value.contains("avc3")||value.contains("h264"))return "video/avc";
        return "";
    }
}

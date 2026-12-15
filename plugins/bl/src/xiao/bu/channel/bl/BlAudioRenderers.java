package xiao.bu.channel.bl;

import android.content.Context;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.DefaultRenderersFactory;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.Renderer;
import com.google.android.exoplayer2.audio.AudioCapabilities;
import com.google.android.exoplayer2.audio.AudioProcessor;
import com.google.android.exoplayer2.audio.AudioRendererEventListener;
import com.google.android.exoplayer2.audio.DefaultAudioSink;
import com.google.android.exoplayer2.audio.MediaCodecAudioRenderer;
import com.google.android.exoplayer2.drm.DrmSessionManager;
import com.google.android.exoplayer2.drm.FrameworkMediaCrypto;
import com.google.android.exoplayer2.mediacodec.MediaCodecInfo;
import com.google.android.exoplayer2.mediacodec.MediaCodecSelector;
import com.google.android.exoplayer2.mediacodec.MediaCodecUtil;
import com.google.android.exoplayer2.util.Util;
import com.google.android.exoplayer2.video.MediaCodecVideoRenderer;
import com.google.android.exoplayer2.video.VideoRendererEventListener;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class BlAudioRenderers extends DefaultRenderersFactory {
    private static final int[] DOLBY={C.ENCODING_AC3,C.ENCODING_E_AC3,C.ENCODING_E_AC3_JOC};
    private final AudioCapabilities capabilities;
    private final boolean allowAc3Passthrough;
    private final float uhdFrameRate;
    private BlDolbyPassthroughRenderer dolby;
    volatile boolean passthroughActive;

    BlAudioRenderers(Context context,boolean allowPassthrough,float uhdFrameRate){
        super(context);
        capabilities=outputCapabilities(context);
        allowAc3Passthrough=allowPassthrough;
        this.uhdFrameRate=uhdFrameRate;
    }

    @Override protected void buildVideoRenderers(Context context,int mode,MediaCodecSelector selector,
            DrmSessionManager<FrameworkMediaCrypto> drm,boolean playClear,boolean decoderFallback,
            Handler handler,VideoRendererEventListener listener,long joiningTime,ArrayList<Renderer> renderers){
        if(uhdFrameRate<=30f||Build.VERSION.SDK_INT<23){
            super.buildVideoRenderers(context,mode,selector,drm,playClear,decoderFallback,
                    handler,listener,joiningTime,renderers);
            return;
        }
        renderers.add(new MediaCodecVideoRenderer(context,selector,joiningTime,drm,playClear,
                decoderFallback,handler,listener,MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY){
            @Override protected float getCodecOperatingRateV23(float speed,Format format,Format[] streams){
                float rate=super.getCodecOperatingRateV23(speed,format,streams);
                if(rate!=CODEC_OPERATING_RATE_UNSET||!BlStreams.isUhd(format.width,format.height))return rate;
                // Progressive DASH tracks often omit the frame rate in the MP4 format.
                return uhdFrameRate*speed;
            }
        });
    }

    @Override protected void buildAudioRenderers(Context context,int mode,MediaCodecSelector selector,
            DrmSessionManager<FrameworkMediaCrypto> drm,boolean playClear,boolean decoderFallback,
            AudioProcessor[] processors,Handler handler,AudioRendererEventListener listener,
            ArrayList<Renderer> renderers){
        dolby=new BlDolbyPassthroughRenderer(handler,listener,new DefaultAudioSink(capabilities,processors));
        renderers.add(dolby);
        renderers.add(new BlFlacAudioRenderer(handler,listener,new DefaultAudioSink(capabilities,processors,true)));
        AudioCapabilities codecOutput=allowAc3Passthrough?capabilities:AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES;
        renderers.add(new MediaCodecAudioRenderer(context,selector,drm,playClear,true,handler,listener,
                new DefaultAudioSink(codecOutput,processors)){
            @Override protected int supportsFormat(MediaCodecSelector codecs,
                    DrmSessionManager<FrameworkMediaCrypto> drm,Format format)throws MediaCodecUtil.DecoderQueryException{
                if(BlDolbyPassthroughRenderer.isEac3(format.sampleMimeType))return FORMAT_UNSUPPORTED_SUBTYPE;
                return super.supportsFormat(codecs,drm,format);
            }
            @Override protected List<MediaCodecInfo> getDecoderInfos(MediaCodecSelector codecs,Format format,boolean secure)
                    throws MediaCodecUtil.DecoderQueryException{
                if(BlDolbyPassthroughRenderer.isEac3(format.sampleMimeType))return Collections.emptyList();
                List<MediaCodecInfo> available=super.getDecoderInfos(codecs,format,secure);
                passthroughActive=!available.isEmpty()&&available.get(0).passthrough;
                return available;
            }
        });
    }

    boolean eac3OutputActive(){return dolby!=null&&dolby.active;}

    private static AudioCapabilities outputCapabilities(Context context){
        AudioManager manager=(AudioManager)context.getSystemService(Context.AUDIO_SERVICE);
        if(Build.VERSION.SDK_INT<21||manager==null||manager.isBluetoothA2dpOn()||manager.isBluetoothScoOn()
                ||manager.isWiredHeadsetOn())return AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES;
        AudioCapabilities advertised=AudioCapabilities.getCapabilities(context);
        if(Build.VERSION.SDK_INT<29)return advertised;
        try{
            return directCapabilities(advertised);
        }catch(Exception unavailable){return advertised;}
    }

    /** Uses the routed AudioTrack query where available, while compiling against the API-14 stub. */
    private static AudioCapabilities directCapabilities(AudioCapabilities advertised)throws Exception{
        Class<?> format=Class.forName("android.media.AudioFormat");
        Class<?> attributes=Class.forName("android.media.AudioAttributes");
        Class<?> formatBuilder=Class.forName("android.media.AudioFormat$Builder");
        Class<?> attributesBuilder=Class.forName("android.media.AudioAttributes$Builder");
        Object usage=attributesBuilder.newInstance();
        attributesBuilder.getMethod("setUsage",int.class).invoke(usage,C.USAGE_MEDIA);
        attributesBuilder.getMethod("setContentType",int.class).invoke(usage,C.CONTENT_TYPE_MOVIE);
        Object media=attributesBuilder.getMethod("build").invoke(usage);
        Method supported=AudioTrack.class.getMethod("isDirectPlaybackSupported",format,attributes);
        ArrayList<Integer> encodings=new ArrayList<>();
        encodings.add(C.ENCODING_PCM_16BIT);
        int maxChannels=2;
        for(int encoding:DOLBY){
            // Before Android 13 a positive query may describe a connected but inactive HDMI route.
            if(Build.VERSION.SDK_INT<33&&!advertised.supportsEncoding(encoding))continue;
            for(int channels:new int[]{8,6,2}){
                if(Build.VERSION.SDK_INT<33&&channels>advertised.getMaxChannelCount())continue;
                Object builder=formatBuilder.newInstance();
                formatBuilder.getMethod("setEncoding",int.class).invoke(builder,encoding);
                formatBuilder.getMethod("setSampleRate",int.class).invoke(builder,48000);
                formatBuilder.getMethod("setChannelMask",int.class).invoke(builder,Util.getAudioTrackChannelConfig(channels));
                if(Boolean.TRUE.equals(supported.invoke(null,formatBuilder.getMethod("build").invoke(builder),media))){
                    encodings.add(encoding);
                    maxChannels=Math.max(maxChannels,channels);
                    break;
                }
            }
        }
        int[] supportedEncodings=new int[encodings.size()];
        for(int i=0;i<supportedEncodings.length;i++)supportedEncodings[i]=encodings.get(i);
        return new AudioCapabilities(supportedEncodings,maxChannels);
    }
}

"""Run the real IJK 0.8.8 selector and nTv's HEVC fallback with synthetic codec lists."""
from pathlib import Path
import os
import subprocess
import tempfile
import zipfile

src = Path(__file__).resolve().parents[1] / 'app/src/main/java/xiao/bu/tv'
gradle = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle'))
artifacts = gradle / 'caches/modules-2/files-2.1/tv.danmaku.ijk.media/ijkplayer-java/0.8.8'
aar = next(artifacts.glob('*/ijkplayer-java-0.8.8.aar'))

def write(folder, package, name, body):
    (folder / (name + '.java')).write_text('package ' + package + ';\n' + body, encoding='utf-8')

with tempfile.TemporaryDirectory(prefix='ntv-hevc-') as tmp:
    out = Path(tmp)
    jar = out / 'ijk.jar'
    with zipfile.ZipFile(aar) as release:
        jar.write_bytes(release.read('classes.jar'))
    write(out, 'android.os', 'Build', 'public class Build {public static class VERSION {public static int SDK_INT=30;}}')
    write(out, 'android.text', 'TextUtils', 'public class TextUtils {public static boolean isEmpty(CharSequence s){return s==null||s.length()==0;}}')
    write(out, 'android.util', 'Log', '''public class Log {
        public static int i(String a,String b){return 0;}
        public static int d(String a,String b){return 0;}
        public static int w(String a,String b){return 0;}
    }''')
    write(out, 'android.media', 'MediaCodecList', '''public class MediaCodecList {
        public static final int REGULAR_CODECS=0;
        public static MediaCodecInfo[] devices;
        public static int reads;
        public MediaCodecList(int type){reads++;}
        public MediaCodecInfo[] getCodecInfos(){return devices;}
        public static int getCodecCount(){return devices.length;}
        public static MediaCodecInfo getCodecInfoAt(int i){return devices[i];}
    }''')
    write(out, 'android.media', 'MediaCodecInfo', '''public class MediaCodecInfo {
        public String name, type="video/hevc";
        public boolean hw=true, encoder, software, broken;
        public CodecCapabilities caps=new CodecCapabilities();
        public MediaCodecInfo(String name){this.name=name;}
        public String getName(){return name;}
        public boolean isEncoder(){return encoder;}
        public boolean isHardwareAccelerated(){return hw;}
        public boolean isSoftwareOnly(){return software;}
        public String[] getSupportedTypes(){return new String[]{type};}
        public CodecCapabilities getCapabilitiesForType(String mime){
            if(broken)throw new IllegalArgumentException();return caps;
        }
        public static class CodecProfileLevel {
            public static final int HEVCProfileMain=1;
            public int profile=1,level=256;
        }
        public static class VideoCapabilities {
            public int maxWidth=3840;
            public boolean isSizeSupported(int width,int height){return width<=maxWidth&&height<=2160;}
        }
        public static class CodecCapabilities {
            public static final String FEATURE_TunneledPlayback="tunnel",FEATURE_SecurePlayback="secure";
            public String feature="";
            public CodecProfileLevel[] profileLevels={new CodecProfileLevel()};
            public VideoCapabilities video=new VideoCapabilities();
            public VideoCapabilities getVideoCapabilities(){return video;}
            public boolean isFeatureRequired(String f){return f.equals(feature);}
        }
    }''')
    write(out, 'xiao.bu.tv', 'HevcCheck', '''import android.media.*;
    import android.os.Build;
    import tv.danmaku.ijk.media.player.IjkMediaPlayer;
    public class HevcCheck {
        static String ijk(){
            return IjkMediaPlayer.DefaultMediaCodecSelector.sInstance.onMediaCodecSelect(null,"video/hevc",1,150);
        }
        static void check(boolean b){if(!b)throw new AssertionError();}
        static String fallback(int profile){return VideoDecoderSupport.findHevcCodec2(profile,3840,2160);}
        public static void main(String[] args){
            MediaCodecInfo omx=new MediaCodecInfo("OMX.qcom.video.decoder.hevc");
            MediaCodecInfo qti=new MediaCodecInfo("c2.qti.hevc.decoder");
            MediaCodecInfo aml=new MediaCodecInfo("c2.amlogic.hevc.decoder");
            MediaCodecList.devices=new MediaCodecInfo[]{qti,omx};
            check(omx.name.equals(ijk()));
            MediaCodecList.devices=new MediaCodecInfo[]{qti};
            check(ijk()==null && qti.name.equals(fallback(1)));
            check(fallback(2)==null);
            qti.caps.profileLevels[0].profile=2;
            check(qti.name.equals(fallback(2)));
            qti.caps.video.maxWidth=1920;
            check(fallback(2)==null);
            for(int i=0;i<10;i++){
                MediaCodecInfo bad=new MediaCodecInfo("c2.vendor.hevc.decoder");
                switch(i){
                    case 0:bad.hw=false;break; case 1:bad.software=true;break;
                    case 2:bad.encoder=true;break; case 3:bad.name="c2.android.hevc.decoder";break;
                    case 4:bad.name+=".secure";break; case 5:bad.caps.feature="secure";break;
                    case 6:bad.caps.feature="tunnel";break; case 7:bad.broken=true;break;
                    case 8:bad.type="video/avc";break; case 9:bad.name="c2.google.hevc.decoder";break;
                }
                MediaCodecList.devices=new MediaCodecInfo[]{bad,aml};
                check(aml.name.equals(fallback(1)));
                MediaCodecList.devices=new MediaCodecInfo[]{bad};
                check(fallback(1)==null);
            }
            Build.VERSION.SDK_INT=25;int reads=MediaCodecList.reads;
            check(fallback(1)==null&&MediaCodecList.reads==reads);
            System.out.println("PASS real IJK 0.8.8 and simulated Codec2 HEVC, profiles, sizes, secure, software and legacy guards");
        }
    }''')
    sources = [*out.glob('*.java'), src / 'VideoDecoderSupport.java', src / 'TenBitVideoSupport.java']
    jdk = Path(os.environ['JAVA_HOME']) / 'bin'
    subprocess.run([str(jdk / 'javac'), '-encoding','UTF-8','-cp',str(jar),'-d',tmp,*map(str,sources)], check=True)
    subprocess.run([str(jdk / 'java'),'-cp',tmp + os.pathsep + str(jar),'xiao.bu.tv.HevcCheck'], check=True)

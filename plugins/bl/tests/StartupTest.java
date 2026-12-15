package xiao.bu.channel.bl;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Arrays;

/** Standalone JVM checks for the two Android 4.0 playback helpers. */
public final class StartupTest {
    private static void check(boolean ok){
        if(!ok)throw new AssertionError();
    }

    private static void clock(){
        BlFirstFrameClock c=new BlFirstFrameClock();
        c.reset(0);
        check(!c.advanced(0,0)&&!c.advanced(100,400)&&c.advanced(133,460));
        c.reset(132000);
        check(!c.advanced(0,500)&&!c.advanced(132000,510));
        c.seekComplete();
        check(!c.advanced(132000,600)&&!c.advanced(132000,1200));
        check(!c.advanced(130000,1220)&&!c.advanced(130066,1300)&&c.advanced(130133,1360));
        c.reset(5000);
        c.seekComplete();
        check(!c.advanced(0,0)&&!c.advanced(7000,100)); // a jump is not playback
        check(!c.advanced(7000,500)&&c.advanced(7166,666));
        c.reset(9000);
        check(!c.advanced(8000,900)&&c.advanced(9140,1100)); // missing callback
    }

    private static class Reader extends Socket {
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        int buffer=64000;
        public int getSendBufferSize(){return buffer;}
        public void setSendBufferSize(int value){buffer=value;}
        public OutputStream getOutputStream(){return bytes;}
    }

    private static void prefix()throws Exception{
        byte[] media=new byte[BlMp4Prefix.LIMIT+111];
        for(int i=0;i<media.length;i++)media[i]=(byte)(i*17);
        byte[] header={1,2,3};
        BlMp4Prefix prefix=new BlMp4Prefix(header,media.length);
        Reader early=new Reader();
        check(prefix.replay(early)==0&&early.bytes.size()==0);
        prefix.append(media,media.length);
        for(int i=0;i<2;i++){
            Reader reader=new Reader();
            int n=prefix.replay(reader);
            check(n==BlMp4Prefix.LIMIT&&reader.buffer==64000);
            byte[] data=reader.bytes.toByteArray();
            check(Arrays.equals(Arrays.copyOf(data,header.length),header));
            check(Arrays.equals(Arrays.copyOfRange(data,header.length,data.length),Arrays.copyOf(media,n)));
            ByteArrayInputStream in=new ByteArrayInputStream(media);
            prefix.verify(in,media.length,n,new byte[137]);
            check(in.available()==111&&in.read()==(media[n]&255));
        }
        for(int i=0;i<3;i++){
            byte[] bad=media.clone();
            if(i==0)bad[120]++;
            if(i==1)bad=Arrays.copyOf(media,512);
            try{
                prefix.verify(new ByteArrayInputStream(bad),media.length+(i==2?1:0),32768,new byte[512]);
                throw new AssertionError("Inconsistent upstream accepted");
            }catch(IOException expected){}
        }
    }

    public static void main(String[] args)throws Exception{
        clock();
        prefix();
        System.out.println("BL startup: clock and MP4 probe checks passed");
    }
}

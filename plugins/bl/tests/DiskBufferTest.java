package xiao.bu.channel.bl;

import android.content.Context;
import java.io.File;
import java.util.Arrays;
import okhttp3.*;

/** Run with the test-only cache directory supplied by disk_buffer_unit.py. */
public final class DiskBufferTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}

    public static void main(String[] args)throws Exception{
        File dir=new File(args[0]);
        BlDiskBuffer cache=new BlDiskBuffer(new Context(){
            public File getCacheDir(){return dir;}
        });
        String url="https://fixture.invalid/clip.mp4";
        int size=BlDiskBuffer.WRITE_BYTES;
        Response response=new Response.Builder().request(new Request.Builder().url(url).build())
            .protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
            .header("Content-Range","bytes 0-0/8388608")
            .body(ResponseBody.create(null,new byte[1])).build();
        byte[] data=new byte[size+34];
        byte[] out=new byte[size+34];
        try{
            BlDiskBuffer.Resource resource=cache.observe(url,response,BlMediaRange.received(response));
            check(resource!=null);
            for(int i=0;i<32;i++){
                // Force writes of different lengths to reuse the same byte arrays.
                int count=i<8?size:i%2==0?17:size+17;
                long offset=(long)i*2*size;
                Arrays.fill(data,(byte)(i+1));
                cache.offer(resource,offset,data,7,count);
                Arrays.fill(data,(byte)0);
                long deadline=System.nanoTime()+2000000000L;
                int got;
                do{
                    got=cache.read(resource,offset,out,0,out.length);
                    if(got>=count)break;
                    Thread.sleep(2);
                }while(System.nanoTime()<deadline);
                check(got==count);
                for(int j=0;j<count;j++)check(out[j]==(byte)(i+1));
                check(cache.find(url,offset+count)==null);
            }
            // Exercise saturation and shutdown with an active writer.
            for(int i=0;i<100;i++)cache.offer(resource,4194304L+i*size,data,0,size);
            cache.invalidate(resource);
            check(cache.find(url,0)==null);
        }finally{
            cache.close();response.close();
        }
        check(!cache.acceptsWrites()&&!new File(dir,BlDiskBuffer.FILE_NAME).exists());
        System.out.println("PASS: reused writes, short tails, source isolation, queue saturation and close");
    }
}

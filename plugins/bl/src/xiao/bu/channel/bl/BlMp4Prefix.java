package xiao.bu.channel.bl;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/** ICS opens extra, short-lived GETs while the original MP4 is still streaming. */
final class BlMp4Prefix {
    static final int LIMIT=256*1024;
    private final byte[] headers;
    private final byte[] bytes=new byte[LIMIT];
    private final long length;
    private volatile int size;

    BlMp4Prefix(byte[] headers,long length){
        this.headers=headers;
        this.length=length;
    }

    // One writer. A published byte is never overwritten, even when probes overlap.
    void append(byte[] buffer,int count){
        int offset=size;
        int n=Math.min(count,LIMIT-offset);
        if(n>0){
            System.arraycopy(buffer,0,bytes,offset,n);
            size=offset+n;
        }
    }

    int replay(Socket socket)throws IOException{
        int count=size;
        if(count<32768)return 0;
        // Keep loopback writes close to the reader so small probes close before we
        // open another upstream connection. A real reader can continue below.
        int previous;
        try{
            previous=socket.getSendBufferSize();
            socket.setSendBufferSize(16384);
        }catch(IOException unavailable){return 0;}
        OutputStream out=socket.getOutputStream();
        out.write(headers);
        for(int offset=0;offset<count;offset+=16384){
            count=size;
            out.write(bytes,offset,Math.min(16384,count-offset));
        }
        try{socket.setSendBufferSize(previous);}catch(IOException ignored){}
        return count;
    }

    // A second full reader needs its own upstream. Fail closed if the object changed.
    void verify(InputStream in,long contentLength,int sent,byte[] buffer)throws IOException{
        if(contentLength!=length)throw new IOException("MP4 length changed");
        for(int offset=0;offset<sent;){
            int n=in.read(buffer,0,Math.min(buffer.length,sent-offset));
            if(n<=0)throw new IOException("Incomplete MP4 prefix");
            for(int i=0;i<n;i++)if(buffer[i]!=bytes[offset+i])throw new IOException("MP4 prefix changed");
            offset+=n;
        }
    }
}

"""Compile actual output boundary and failure classifier; upstream failures stay visible."""
from pathlib import Path
import subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'app/src/main/java/xiao/bu/tv/HlsProxyServer.java').read_text(encoding='utf-8')
def method(signature):
 start=s.index(signature); i=s.index('{',start)+1; depth=1
 while depth:
  depth+=(s[i]=='{')-(s[i]=='}'); i+=1
 return s[start:i]
java='import java.io.*;import java.net.*;import java.util.*; class Check { '+method('    private static final class PlayerOutputFailure')+method('    private static final class PlayerOutputStream')+method('    private static boolean isPlayerDisconnect(')+method('    void disconnectPlayerRequests()')+r'''
final List<Socket> clientSockets=new ArrayList<>();
static class Client extends Socket {
 final InetAddress address;boolean closed;
 Client(InetAddress address){this.address=address;}
 public InetAddress getInetAddress(){return address;}
 public void close(){closed=true;}
}
static void check(boolean value){if(!value)throw new AssertionError();}
public static void main(String[] args)throws Exception {
 for(String message:new String[]{"Broken pipe","sendto failed: EPIPE (Broken pipe)","Connection reset"}) {
  OutputStream bad=new OutputStream(){public void write(int b)throws IOException{throw new SocketException(message);}};
  try{new PlayerOutputStream(bad).write(new byte[10],0,10);throw new AssertionError();}
  catch(IOException e){check(isPlayerDisconnect(e));check(isPlayerDisconnect(new IOException(e)));}
  check(!isPlayerDisconnect(new SocketException(message)));
 }
 check(!isPlayerDisconnect(new IOException(new EOFException())));
 ByteArrayOutputStream bytes=new ByteArrayOutputStream();OutputStream out=new PlayerOutputStream(bytes);
 out.write(new byte[]{1,2,3},0,3);out.flush();check(bytes.size()==3);
 Check proxy=new Check();
 Client disconnected=new Client(null),player=new Client(InetAddress.getByName("127.0.0.1")),
   recorder=new Client(InetAddress.getByName("192.0.2.1"));
 proxy.clientSockets.addAll(Arrays.asList(disconnected,player,recorder));
 proxy.disconnectPlayerRequests();
 check(!disconnected.closed&&player.closed&&!recorder.closed);
 System.out.println("PASS output failure detection and null/loopback/remote socket cleanup");
}}
'''
with tempfile.TemporaryDirectory() as tmp:
 p=Path(tmp)/'Check.java';p.write_text(java,encoding='utf-8')
 jdk=Path('C:/Users/Administrator/.jdks/jbr-17.0.14/bin')
 subprocess.run([str(jdk/'javac.exe'),str(p)],check=True)
 subprocess.run([str(jdk/'java.exe'),'-cp',tmp,'Check'],check=True)

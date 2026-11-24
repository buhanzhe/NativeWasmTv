"""Exercise the real attachment reader against successful and broken HTTP responses."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import subprocess
import tempfile
import threading

root = Path(__file__).resolve().parents[1]
payload = '应用与 IJK 日志\n中文错误\n'.encode('utf-8')


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path == '/redirect':
            self.send_response(302)
            self.send_header('Location', '/ok')
            self.end_headers()
            return
        if self.path == '/error':
            self.send_response(503)
            self.end_headers()
            return
        body = b'x' * (4 * 1024 * 1024 + 1) if self.path == '/large' else payload
        self.send_response(200)
        self.send_header('Content-Length', str(len(body) + (10 if self.path == '/truncated' else 0)))
        self.end_headers()
        self.wfile.write(body)
        self.close_connection = True


server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
threading.Thread(target=server.serve_forever, daemon=True).start()
try:
    with tempfile.TemporaryDirectory() as temp:
        source = Path(temp) / 'ExportCheck.java'
        source.write_text('''package xiao.bu.tv;
import java.io.IOException;
public class ExportCheck {
 public static void main(String[] args) throws Exception {
  String base=args[0];
  String text=new String(ManagementLogDownload.read(base+"/ok"),"UTF-8");
  if(!text.equals("应用与 IJK 日志\\n中文错误\\n"))throw new AssertionError(text);
  for(String path:new String[]{"/error","/redirect","/truncated","/large"}) {
   try {ManagementLogDownload.read(base+path);throw new AssertionError(path);}
   catch(IOException expected) {}
  }
  System.out.println("PASS UTF-8 export, HTTP errors, redirects, truncation and size limit");
 }
}''', encoding='utf-8')
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', temp,
                        str(root / 'app/src/main/java/xiao/bu/tv/ManagementLogDownload.java'), str(source)], check=True)
        subprocess.run(['java', '-cp', temp, 'xiao.bu.tv.ExportCheck',
                        f'http://127.0.0.1:{server.server_port}'], check=True)
finally:
    server.shutdown()

"""Local red/blue HLS and Huya DOM fixtures for SurfaceRetirementInstrumentation.

Run the fixture server, then build x86DebugAndroidTest with -PliteKernelFixtures
and -PtestRunner=xiao.bu.tv.SurfaceRetirementInstrumentation. API19 emulators use
http://10.0.2.2:18084; physical devices can use adb reverse tcp:18084 tcp:18084.
Pass -e sourceFrameIsolation true -e base <address> to the runner. For the native
cosmetic test use -e adFixture http://www.huya.com:18084/adfixture and
-e fixtureAddress 10.0.2.2 (or 127.0.0.1 after adb reverse).
"""
import argparse
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import subprocess
import time
from urllib.parse import urlsplit


def generate(directory, ffmpeg):
    for color in ('red', 'blue'):
        output = directory / color
        output.mkdir(parents=True, exist_ok=True)
        subprocess.run([
            ffmpeg, '-v', 'error', '-y', '-f', 'lavfi', '-i',
            f'color={color}:size=320x180:rate=15:duration=30',
            '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=44100:duration=30',
            '-c:v', 'libx264', '-threads', '2', '-preset', 'ultrafast',
            '-pix_fmt', 'yuv420p', '-g', '30', '-keyint_min', '30',
            '-sc_threshold', '0', '-c:a', 'aac', '-b:a', '48k',
            '-f', 'hls', '-hls_time', '2', '-hls_list_size', '0',
            '-hls_segment_filename', str(output / 'seg%d.ts'), str(output / 'live.m3u8'),
        ], check=True)


def handler(directory, delay):
    class Handler(SimpleHTTPRequestHandler):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, directory=str(directory), **kwargs)

        def html(self, body):
            data = body.encode('utf-8')
            self.send_response(200)
            self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Content-Length', str(len(data)))
            self.send_header('Cache-Control', 'no-store')
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            parts = urlsplit(self.path)
            if parts.path == '/adfixture':
                self.html('<html><head></head><body>'
                          '<video id="original-video" src="/original.mp4" preload="none"></video>'
                          '<div id="player-gift-wrap">gift promotion</div>'
                          '<div id="player-ext-wrap">game reservation</div></body></html>')
                return
            if parts.path.startswith('/page/'):
                color = parts.path.rsplit('/', 1)[1]
                if color not in ('red', 'blue'):
                    self.send_error(404)
                    return
                self.html('<html><body style="margin:0;background:black">'
                          '<video autoplay muted playsinline style="width:100%;height:100%" '
                          f'src="/{color}/live.m3u8?{parts.query}"></video></body></html>')
                return
            if parts.path == '/blue/live.m3u8':
                time.sleep(delay)
            super().do_GET()

        def log_message(self, *args):
            pass
    return Handler


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=Path('.codex-tmp/source-frame-fixtures'))
    parser.add_argument('--ffmpeg', default='ffmpeg')
    parser.add_argument('--port', type=int, default=18084)
    parser.add_argument('--delay', type=float, default=2)
    parser.add_argument('--generate-only', action='store_true')
    args = parser.parse_args()
    directory = args.output.resolve()
    generate(directory, args.ffmpeg)
    if not args.generate_only:
        print(f'Frame fixtures at http://127.0.0.1:{args.port}', flush=True)
        ThreadingHTTPServer(('127.0.0.1', args.port), handler(directory, args.delay)).serve_forever()

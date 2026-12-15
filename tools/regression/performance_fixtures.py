"""Playback A/B fixtures. Both versions resolve identical media on one LAN host."""
import hashlib
import shutil
import subprocess

from standard_fixtures import prepare
from standard_regression import digest, write_json

# Keep the first seven case IDs compatible with the original v1.8.2 core matrix.
CORE = ('hls-vod', 'http-ts-live', 'http-mp4', 'ku9-hls', 'ku9-flv', 'cjs-hls', 'cjs-flv')
PATHS = {
    'hls-vod': 'video.m3u8', 'hls-live': 'live.m3u8', 'http-ts-live': 'stream.ts',
    'http-flv': 'video.flv', 'http-mp4': 'video.mp4', 'dash': 'video.mpd',
    'web-mp4': 'page.html', 'web-hls': 'hls.html',
    'ku9-hls': 'ku9/js/speed.js', 'ku9-flv': 'ku9/js/speed.js?format=flv',
    'cjs-hls': 'fixture.cjs?format=hls', 'cjs-flv': 'fixture.cjs?format=flv',
}


def plan(base, cases, trial, hold):
    shift = (trial - 1) % len(cases)
    # KitKat may report the first frame several ticks before its media clock advances.
    # Give both controls a real observation window without relaxing stability checks.
    rows = [{'id': 'primer', 'url': base + '/primer.mp4', 'holdMs': 2000, 'timeoutMs': 16000}]
    for case in cases[shift:] + cases[:shift]:
        prefix = 'webview://' if case.startswith('web-') else ''
        rows.append({'id': case, 'url': prefix + base + '/' + PATHS[case],
                     'holdMs': hold, 'timeoutMs': 25000 if prefix else 16000})
    rows.append({'id': 'finish', 'url': base + '/primer.mp4?finish=1', 'holdMs': 2000, 'timeoutMs': 16000})
    return rows


def cjs(media, base, clang):
    # A different server address must never reuse a script that returns the previous IP.
    site = 'ntv-perf-' + hashlib.sha256(base.encode()).hexdigest()[:12]
    write_json(media / 'fixture.cjs', {
        'id': site, 'v': 1, 'manifest': base + '/fixture-manifest.json',
        'site': {'id': site, 'module': 'fixture', 'hosts': ['media-fixture.invalid'],
                 'qualities': {'high': 'high'}, 'config': base + '/fixture.cjs',
                 'playback': {'page': 'http://media-fixture.invalid/live/{format}',
                              'parameters': {'format': 'hls|flv'}}}})
    script = ("function main(item){return {url:'" + base + "/video.' + "
              "(item.params.format === 'flv' ? 'flv' : 'm3u8')};}")
    write_json(media / 'runtime.json', {
        'protocol': 5, 'id': site, 'version': 1, 'jsApi': 'cjs-v4', 'entry': 'play',
        'engine': 'quickjs', 'qualities': {'high': 'high'}, 'scripts': {'play': script}})
    files = [{'name': 'runtime.json', 'url': base + '/runtime.json', 'abi': 'all',
              'sha256': digest(media / 'runtime.json')}]
    # The CJS v5 installer requires a verified ABI-matched module, even for a JS-only fixture.
    for profile, abi, target, sdk in (
            ('armv7-base', 'armeabi-v7a', 'armv7a-linux-androideabi16', 14),
            ('armv7-perf', 'armeabi-v7a', 'armv7a-linux-androideabi19', 19),
            ('arm64', 'arm64-v8a', 'aarch64-linux-android21', 21)):
        lib = media / f'{profile}.so'
        subprocess.run([clang, '--target=' + target, '-shared', '-fPIC', '-nostdlib', '-s',
                        '-x', 'c', '-', '-o', lib], input=b'int ntv_fixture(void){return 0;}\n',
                       check=True, timeout=30)
        files.append({'name': 'fixture.so', 'url': base + '/' + lib.name, 'sha256': digest(lib),
                      'abi': abi, 'profile': profile, 'minSdk': sdk})
    write_json(media / 'fixture-manifest.json', {'protocol': 5, 'id': site, 'version': 1, 'files': files})


def generate(media, base, args):
    prepare(media, args.ffmpeg)
    shutil.copyfile(media / 'video.mp4', media / 'primer.mp4')
    for ext, required in [('ts', 'http-ts-live' in args.cases),
                          ('flv', any(c.endswith('-flv') for c in args.cases)), ('mpd', 'dash' in args.cases)]:
        if required:
            output = 'stream.ts' if ext == 'ts' else 'video.' + ext
            subprocess.run([args.ffmpeg, '-hide_banner', '-loglevel', 'error', '-y', '-i', 'video.mp4',
                            '-c', 'copy', output], cwd=media, timeout=60, check=True)
    (media / 'hls.html').write_text((media / 'page.html').read_text(encoding='utf8').replace(
        'video.mp4', 'video.m3u8'), encoding='utf8')
    script = media / 'ku9/js/speed.js'
    script.parent.mkdir(parents=True, exist_ok=True)
    script.write_text("function main(item){return {url:'" + base + "/video.' + "
                      "(ku9.getQuery(item.url,'format') === 'flv' ? 'flv' : 'm3u8')};}", encoding='utf8')
    if any(case.startswith('cjs-') for case in args.cases):
        cjs(media, base, args.clang)
    for trial in range(1, args.rounds + 1):
        write_json(media / f'{trial}.json', plan(base, args.cases, trial, args.hold_ms))

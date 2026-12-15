"""Paired Android playback benchmarks. See PERFORMANCE.md for setup and exit codes."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager, nullcontext
import csv
from datetime import datetime
from ipaddress import IPv4Address
import json
import os
from pathlib import Path
import re
import select
import shutil
import signal
import socket
import subprocess
import tempfile
import threading
import time
import uuid

from performance_fixtures import CORE, PATHS, generate, plan
from performance_report import EXIT, FIELDS, VERSIONS, load_samples, render, score
from standard_fixtures import FixtureServer
from standard_regression import ROOT, STOP, digest, run, say, write_json

HERE = Path(__file__).resolve().parent
DEVICES = {d['name']: d for d in json.loads((HERE / 'standard_devices.json').read_text(encoding='utf8'))['devices']}
PACKAGES = {'baseline': 'xiao.bu.tv.perf182', 'current': 'xiao.bu.tv.perfcurrent'}
RUNNER = 'xiao.bu.tv.PlaybackAbInstrumentation'
BASELINE = '955fb9fc90c1d6e19c2d46b681c5b6e1e5c28465'


def build(tree, version, abis, out):
    tree = tree.resolve()
    head = run(['git', 'rev-parse', 'HEAD'], cwd=tree).decode().strip()
    dirty = run(['git', 'status', '--porcelain', '--untracked-files=normal'], cwd=tree).decode().strip()
    if version == 'baseline' and (head != BASELINE or dirty):
        raise ValueError('Baseline must be a clean v1.8.2 worktree at ' + BASELINE)
    package = PACKAGES[version]
    probe = HERE / 'performance'
    apks = {}
    # Gradle can treat the 8.3 alias in Windows TEMP as a different lock path.
    scratch = ROOT / '.codex-tmp'
    scratch.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='ntv-ab-', dir=scratch) as tmp:
        workspace = Path(tmp)
        wrapper = 'gradlew.bat' if os.name == 'nt' else 'gradlew'
        cmd = [tree / wrapper, '--max-workers=2', '--project-cache-dir', workspace / 'cache',
               '-I', probe / 'probe.gradle', f'-PperfOutput={workspace}', f'-PperfProbe={probe}',
               f'-PapplicationIdOverride={package}', f'-PtestRunner={RUNNER}']
        for abi in sorted(abis):
            cmd.extend([f':app:assemble{abi.capitalize()}Debug', f':app:assemble{abi.capitalize()}DebugAndroidTest'])
        log = out / f'{version}-build.log'
        say(f'{version}: building {package} ({head[:8]})')
        with log.open('wb') as stream:
            subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, check=True, cwd=tree, timeout=900)
        base = workspace / 'app/outputs/apk'
        for abi in sorted(abis):
            apks[abi] = []
            for path, suffix in ((base, ''), (base / 'androidTest', '.test')):
                path = path / abi / 'debug'
                meta = json.loads((path / 'output-metadata.json').read_text(encoding='utf8'))
                item, = meta['elements']
                if meta['applicationId'] != package + suffix:
                    raise ValueError('Expected isolated package ' + package + suffix)
                if not suffix and version == 'baseline' and item['versionName'] != '1.8.2':
                    raise ValueError('Unexpected baseline version')
                apk = out / f'{version}-{abi}{suffix}.apk'
                shutil.copyfile(path / item['outputFile'], apk)
                apks[abi].append({'name': apk.name, 'sha256': digest(apk), 'versionName': item['versionName']})
    info = {'git': head, 'dirty': bool(dirty), 'package': package, 'apks': apks}
    write_json(out / f'{version}.json', info)
    return apks


def parse_batch(text, expected, trial, version, version_name):
    rows = [json.loads(line) for line in re.findall(r'(?m)^INSTRUMENTATION_STATUS: stream=AB_CASE (.+)$', text)]
    if (re.findall(r'(?m)^INSTRUMENTATION_RESULT: stream=AB_COMPLETE=(\d+)\r*$', text) != [str(len(expected))]
            or re.findall(r'(?m)^INSTRUMENTATION_CODE: (-?\d+)\r*$', text) != ['-1']
            or [row['case'] for row in rows] != [case['id'] for case in expected]):
        raise ValueError('Probe stopped, missed or reordered cases')
    if any(row['package'] != PACKAGES[version] or row['versionName'] != version_name
           or row['round'] != str(trial) for row in rows):
        raise ValueError('Mismatched APK or trial')
    if rows[0]['status'] != 'stable' or rows[-1]['status'] != 'stable':
        raise ValueError('Warmup or final control video failed')
    return rows[1:-1]


@contextmanager
def usb_fixture(adb, port):
    """Pair the test APK's loopback requests with one local fixture server. No adb reverse on KitKat."""
    forward = int(run([*adb, 'forward', 'tcp:0', 'tcp:62022']).strip())
    stop = threading.Event()

    def serve():
        while not stop.is_set():
            try:
                with socket.create_connection(('127.0.0.1', forward), timeout=3) as device:
                    while not stop.is_set() and not select.select([device], [], [], .25)[0]:
                        pass
                    if stop.is_set():
                        return
                    initial = device.recv(65536)
                    if not initial:
                        stop.wait(.15)  # Android instrumentation is still starting.
                        continue
                    with socket.create_connection(('127.0.0.1', port), timeout=3) as origin:
                        origin.sendall(initial)
                        peers = {device: origin, origin: device}
                        connected = True
                        while connected and not stop.is_set():
                            for sender in select.select(list(peers), [], [], .25)[0]:
                                data = sender.recv(65536)
                                if not data:
                                    connected = False
                                    break
                                peers[sender].sendall(data)
            except OSError:
                stop.wait(.15)

    try:
        with ThreadPoolExecutor(max_workers=8) as workers:
            for _ in range(8):
                workers.submit(serve)
            try:
                yield
            finally:
                stop.set()
    finally:
        run([*adb, 'forward', '--remove', f'tcp:{forward}'])


def probe(adb, spec, out, base, trial, version, version_name, args):
    package = PACKAGES[version]
    cases = plan(base, args.cases, trial, args.hold_ms)
    log = out / f'{trial}-{version}.log'
    cmd = [*adb, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'batch', str(trial),
           '-e', 'plan', f'{base}/{trial}.json', '-e', 'usbBridge', str(args.usb).lower(),
           f'{package}.test/{RUNNER}']
    timeout = 65 + sum(row['timeoutMs'] + row['holdMs'] for row in cases) / 1000
    deadline = time.monotonic() + timeout
    tunnel = usb_fixture(adb, args.port) if args.usb else nullcontext()
    with tunnel, log.open('wb') as stream, subprocess.Popen(cmd, stdout=stream, stderr=subprocess.STDOUT) as proc:
        try:
            if spec['sdk'] >= 21:
                # Some MIUI builds suppress an instrumentation-initiated Activity launch.
                STOP.wait(3)
                focus = run([*adb, 'shell', 'dumpsys', 'activity', 'activities']).decode('utf8', 'replace')
                if proc.poll() is None and not any(package + '/' in line for line in focus.splitlines()
                                                   if 'mResumedActivity' in line or 'mFocusedActivity' in line):
                    run([*adb, 'shell', 'am', 'start', '-n', f'{package}/xiao.bu.tv.MainActivity'])
            while proc.poll() is None:
                if STOP.wait(.5) or time.monotonic() > deadline:
                    raise TimeoutError('Stopped or timed out waiting for instrumentation')
            if proc.returncode:
                raise RuntimeError(f'ADB exited {proc.returncode}')
        finally:
            if proc.poll() is None:
                proc.kill()
            run([*adb, 'shell', 'am', 'force-stop', package])
    return parse_batch(log.read_text(encoding='utf8', errors='replace'), cases, trial, version, version_name)


def installed_matches(adb, package, sha256):
    """Avoid a second install-sized allocation on low-storage TV boxes."""
    try:
        locations = run([*adb, 'shell', 'pm', 'path', package]).decode().splitlines()
        paths = [line[8:] for line in locations if line.startswith('package:/')]
        if len(paths) != 1 or not paths[0].endswith('.apk'):
            return False
        with tempfile.TemporaryDirectory(prefix='ntv-installed-') as tmp:
            copy = Path(tmp) / 'installed.apk'
            run([*adb, 'pull', paths[0], copy])
            return digest(copy) == sha256
    except (OSError, RuntimeError, subprocess.TimeoutExpired):
        return False


def device(name, out, base, artifacts, args):
    spec = DEVICES[name]
    serial = spec['serial']
    adb = [args.adb, '-s', serial]
    lock = ROOT / '.codex-tmp/standard-regression-locks' / (serial.replace(':', '_') + '.lock')
    lock.parent.mkdir(parents=True, exist_ok=True)
    logs = out / name
    logs.mkdir()
    errors, rows = [], []
    try:
        with lock.open('x', encoding='utf8') as stream:
            json.dump({'pid': os.getpid(), 'directory': str(out)}, stream)
    except FileExistsError:
        return [], [f'{name}: device already locked']
    try:
        if int(run([*adb, 'shell', 'getprop', 'ro.build.version.sdk'])) != spec['sdk']:
            raise RuntimeError('Connected device API does not match standard_devices.json')
        abi = 'arm64' if spec['sdk'] >= 21 else 'arm32'
        for version in VERSIONS:
            for apk in artifacts[version][abi]:
                if STOP.is_set():
                    raise InterruptedError('Interrupted')
                package = PACKAGES[version] + ('.test' if apk['name'].endswith('.test.apk') else '')
                if installed_matches(adb, package, apk['sha256']):
                    say(f'{name} {package}: installed SHA-256 matches, reusing APK')
                    continue
                response = run([*adb, 'install', '-r', out / apk['name']], timeout=120)
                if b'Success' not in response:
                    raise RuntimeError(f"Install {apk['name']}: {response.decode('utf8', 'replace')[-500:]}")
            run([*adb, 'shell', 'am', 'force-stop', PACKAGES[version]])
        with (logs / 'samples.csv').open('w', encoding='utf-8-sig', newline='') as stream:
            writer = csv.DictWriter(stream, FIELDS, extrasaction='ignore')
            writer.writeheader()
            for trial in range(1, args.rounds + 1):
                for version in VERSIONS if trial % 2 else reversed(VERSIONS):
                    if STOP.is_set():
                        raise InterruptedError('Interrupted')
                    say(f'{name} {trial}/{args.rounds} {version}')
                    try:
                        version_name = artifacts[version][abi][0]['versionName']
                        measured = probe(adb, spec, logs, base, trial, version, version_name, args)
                    except Exception as exc:
                        errors.append(f'{name}/{trial}-{version}.log: {exc}')
                        continue
                    for row in measured:
                        row.update(phase='live', device=name, trial=trial, version=version)
                        writer.writerow(row)
                        rows.append(row)
                    stream.flush()
    except Exception as exc:
        errors.append(f'{name}: {exc}')
    finally:
        lock.unlink()
    return rows, errors


def benchmark(out, args):
    abis = {'arm64' if DEVICES[name]['sdk'] >= 21 else 'arm32' for name in args.devices}
    artifacts = {}
    for version, tree in zip(VERSIONS, (args.baseline_tree, ROOT)):
        if STOP.is_set():
            raise InterruptedError('Interrupted')
        artifacts[version] = build(tree, version, abis, out)
    if args.mode == 'build':
        return [], []
    base = 'http://127.0.0.1:62020' if args.usb else f'http://{args.fixture_host}:{args.port}'
    rows, errors = [], []
    with tempfile.TemporaryDirectory(prefix='ntv-media-') as tmp:
        generate(Path(tmp), base, args)
        server = FixtureServer(tmp, str(args.fixture_host), args.port)
        server.start()
        try:
            with ThreadPoolExecutor(max_workers=len(args.devices)) as pool:
                futures = [pool.submit(device, name, out, base, artifacts, args) for name in args.devices]
                for future in futures:
                    measured, failures = future.result()
                    rows.extend(measured)
                    errors.extend(failures)
        finally:
            server.close()
            server.save(out / 'requests.json')
    with (out / 'samples.csv').open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.DictWriter(stream, FIELDS, extrasaction='ignore')
        writer.writeheader()
        writer.writerows(rows)
    return rows, errors


def arguments(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('mode', choices=('run', 'build', 'report'))
    p.add_argument('--device', dest='devices', choices=DEVICES, action='append')
    p.add_argument('--case', dest='cases', choices=PATHS, action='append')
    p.add_argument('--rounds', type=int, default=10)
    p.add_argument('--hold-ms', type=int, default=10000)
    p.add_argument('--margin-ms', type=int, default=80)
    p.add_argument('--margin-percent', type=int, default=5)
    p.add_argument('--output', type=Path, help='new directory, must not already exist')
    p.add_argument('--baseline-tree', type=Path, help='clean v1.8.2 checkout for run/build')
    p.add_argument('--fixture-host', type=IPv4Address, help='LAN address accessible from all devices')
    p.add_argument('--usb', action='store_true', help='serve test media over USB, including on Android 4.x')
    p.add_argument('--port', type=int, default=18766)
    p.add_argument('--adb', default='adb')
    p.add_argument('--ffmpeg', default='ffmpeg')
    p.add_argument('--clang', help='Android NDK clang for CJS fixture')
    p.add_argument('--input', type=Path, help='samples.csv for offline report')
    p.add_argument('--phase', default='live', help='use core for legacy v1.8.2 CSV')
    args = p.parse_args(argv)
    args.devices = args.devices or list(DEVICES)
    args.cases = args.cases or list(CORE)
    if len(set(args.devices)) != len(args.devices) or len(set(args.cases)) != len(args.cases):
        p.error('Duplicate device/case')
    if args.rounds < 1 or not 1000 <= args.hold_ms <= 30000 or min(args.margin_ms, args.margin_percent) < 0:
        p.error('Expected rounds >= 1, 1000 <= hold-ms <= 30000 and nonnegative margins')
    if args.mode == 'report' and not args.input:
        p.error('report requires --input')
    if args.mode != 'report' and not args.baseline_tree:
        p.error('run/build requires --baseline-tree')
    if args.mode == 'run':
        if args.usb:
            if args.fixture_host:
                p.error('Choose --usb or --fixture-host, not both')
            args.fixture_host = IPv4Address('127.0.0.1')
        if not args.fixture_host or not 1 <= args.port <= 65535:
            p.error('run requires --fixture-host and a valid port')
        if any(c.startswith('cjs-') for c in args.cases) and not args.clang:
            p.error('CJS cases require --clang pointing to Android NDK clang')
    return args


def main(argv=None):
    args = arguments(argv)
    out = (args.output or ROOT / 'output/performance-ab' /
           (datetime.now().strftime('%Y%m%d-%H%M%S-') + uuid.uuid4().hex[:6])).resolve()
    out.mkdir(parents=True, exist_ok=False)
    say(f'Output: {out}')
    signal.signal(signal.SIGINT, lambda *_: STOP.set())
    rows, errors = [], []
    try:
        if args.mode == 'report':
            source = f'历史文件 {args.input.name}，阶段 {args.phase}'
            rows = list(load_samples(args.input, args.phase))
        else:
            source = '本次隔离包实测（USB）' if args.usb else '本次隔离包实测（局域网）'
            rows, errors = benchmark(out, args)
            if args.mode == 'build':
                return 0
    except Exception as exc:
        errors.append(str(exc))
        say(str(exc))
    if STOP.is_set():
        errors.append('Interrupted')
    try:
        result = score(rows, args.devices, args.cases, args, errors)
    except (ValueError, KeyError, TypeError) as exc:
        result = score([], args.devices, args.cases, args, errors + [str(exc)])
    result['source'] = source
    render(result, out)
    say(f"{result['status']}: {out / 'report.md'}")
    return EXIT[result['status']]


if __name__ == '__main__':
    raise SystemExit(main())

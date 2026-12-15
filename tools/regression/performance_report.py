"""Offline scoring for both performance_ab.py and the historical v1.8.2 matrix CSV."""
import csv
from math import ceil
from statistics import median

from standard_regression import write_json

VERSIONS = ('baseline', 'current')
FIELDS = ('phase', 'device', 'version', 'trial', 'case', 'status', 'firstMs', 'watchMs',
          'playedMs', 'maxGapMs', 'maxBufferMs', 'width', 'height', 'readiness', 'backend',
          'meanOutputFps', 'versionName', 'android', 'effectiveWebEngine', 'continuousTs', 'error', 'timing')
HISTORICAL = {'4.0.4': 'android-4.0.4', '4.4.4': 'android-4.4', '7.1.1': 'android-7.1'}
EXIT = {'PASS': 0, 'FAIL': 1, 'INCOMPLETE': 2}


def load_samples(path, phase):
    with path.open(encoding='utf-8-sig', newline='') as stream:
        for row in csv.DictReader(stream):
            if row['phase'] != phase:
                continue
            # Older matrix probes recorded the backend, video size and firstMs
            # but did not write the frame detection method on API 19+.
            if (row['version'] in ('182', '183') and not row.get('readiness') and row.get('firstMs')
                    and int(row.get('width') or 0) > 0 and int(row.get('height') or 0) > 0):
                row['readiness'] = 'legacy-unspecified'
            row['device'] = HISTORICAL.get(row['device'], row['device'])
            row['version'] = {'182': 'baseline', '183': 'current'}.get(row['version'], row['version'])
            yield row


def number(row, key):
    value = row.get(key)
    if value is None or value == '':
        return None
    if not str(value).isdigit():
        raise ValueError(f'Invalid {key}: {value!r}')
    return int(value)


def stable(row, hold):
    return (row.get('status') == 'stable' and not row.get('error')
            and number(row, 'watchMs') >= hold and number(row, 'playedMs') >= hold * .72
            and number(row, 'maxGapMs') < 2500 and number(row, 'maxBufferMs') < 2200)


def summarize(rows, rounds, hold):
    first, stable_count, short, incomplete = {}, 0, 0, []
    for trial in range(1, rounds + 1):
        row = rows.get(trial)
        if not row or row.get('status') not in ('stable', 'interrupted', 'no-first-frame'):
            incomplete.append(trial)
            continue
        value = number(row, 'firstMs')
        if row['status'] == 'no-first-frame':
            if value is not None:
                incomplete.append(trial)
            continue
        if (not value or not row.get('readiness') or not row.get('backend')
                or not number(row, 'width') or not number(row, 'height')):
            incomplete.append(trial)
            continue
        first[trial] = value
        if any(number(row, key) is None for key in ('watchMs', 'playedMs', 'maxGapMs', 'maxBufferMs')):
            incomplete.append(trial)
        elif row['status'] == 'stable' and number(row, 'watchMs') < hold:
            short += 1
        elif stable(row, hold):
            stable_count += 1
    return {'starts': len(first), 'stable': stable_count, 'missing': incomplete, 'short': short,
            'successRate': round(len(first) / rounds, 4), 'stableRate': round(stable_count / rounds, 4),
            'readiness': sorted({row['readiness'] for row in rows.values() if row.get('readiness')})}, first


def compare(device, case, samples, args):
    a, b = (summarize(samples.get((device, case, version), {}), args.rounds, args.hold_ms)
            for version in VERSIONS)
    old, new = a[0], b[0]
    pairs = sorted(a[1].keys() & b[1].keys())
    missing, failures = [], []
    for label, summary, first in (('基线', *a), ('候选', *b)):
        times = sorted(first[i] for i in pairs)
        summary['p50'] = median(times) if times else None
        summary['p90'] = times[ceil(len(times) * .9) - 1] if times else None
        if summary['missing']:
            missing.append(f"{label}缺测轮次 {','.join(map(str, summary['missing']))}")
        if summary['short']:
            missing.append(f"{label}观察不足 {summary['short']} 次")
    if new['stable'] + len(new['missing']) + new['short'] < args.rounds:
        failures.append('候选未全数稳定')
    if not pairs:
        missing.append('没有可比首帧')
    else:
        for metric in ('p50', 'p90'):
            limit = max(args.margin_ms, old[metric] * args.margin_percent / 100)
            if new[metric] - old[metric] > limit:
                failures.append(metric.upper() + ' 变慢')
    if not missing and not failures and len(pairs) < args.rounds:
        missing.append('基线缺少可比首帧')
    return {'device': device, 'case': case, 'baseline': old, 'current': new,
            'pairs': len(pairs), 'deltaMs': new['p50'] - old['p50'] if pairs else None,
            'status': 'INCOMPLETE' if missing else 'FAIL' if failures else 'PASS',
            'reasons': missing + failures}


def score(rows, devices, cases, args, errors):
    samples = {}
    for row in rows:
        key = row['device'], row['case'], row['version']
        if key[0] not in devices or key[1] not in cases:
            continue
        trial = int(row['trial'])
        if key[2] not in VERSIONS or not 1 <= trial <= args.rounds:
            raise ValueError(f'Unexpected sample: {key} round {trial}')
        bucket = samples.setdefault(key, {})
        if trial in bucket:
            raise ValueError(f'Duplicate sample: {key} round {trial}')
        bucket[trial] = row
    checks = [compare(device, case, samples, args) for device in devices for case in cases]
    if not checks:
        raise ValueError('Empty device/case matrix')
    status = 'INCOMPLETE' if errors else max((row['status'] for row in checks), key=EXIT.get)
    return {'status': status, 'rounds': args.rounds, 'watchMs': args.hold_ms,
            'marginMs': args.margin_ms, 'marginPercent': args.margin_percent,
            'checks': checks, 'errors': errors}


def render(result, out):
    write_json(out / 'report.json', result)
    rounds = result['rounds']
    counts = '，'.join(f"{key} {sum(row['status'] == key for row in result['checks'])}" for key in EXIT)
    lines = [f"# nTv 1.8.2 → 候选版 · {result['status']}", '', f"设备与来源组合：{counts}。", '',
             f"来源：{result['source']}。每版 {rounds} 轮，每次观察至少 {result['watchMs']} ms。",
             f"首帧 P50 / P90 取同轮两版都出帧的样本，变慢超过 max({result['marginMs']} ms, "
             f"{result['marginPercent']}%) 即失败。计数分母包含所有预定轮次。",
             '首帧为探针观测值；legacy-video-clock、web-media-clock 依据播放时钟推断，并非逐帧画面验证。', '',
             '| 设备 | 来源 | 首帧成功 旧→新 | 稳定 旧→新 | 配对 | P50 旧→新 (ms) | Δ (ms) | P90 旧→新 (ms) | 判定 |',
             '|---|---|---:|---:|---:|---:|---:|---:|---|']
    for row in result['checks']:
        def pair(key, count=False):
            values = [row[v][key] for v in VERSIONS]
            return ' → '.join('—' if n is None else f'{n}/{rounds}' if count else f'{n:g}' for n in values)
        delta = '—' if row['deltaMs'] is None else f"{row['deltaMs']:+g}"
        notes = '，'.join(row['reasons'])
        label = row['case'].upper().replace('KU9-', 'Ku9JS → ').replace('CJS-', 'CJS → ')
        lines.append(f"| {row['device']} | {label} | {pair('starts', True)} | {pair('stable', True)} | "
                     f"{row['pairs']} | {pair('p50')} | {delta} | {pair('p90')} | {row['status']} {notes} |")
    if result['errors']:
        lines.extend(['', '## 运行错误', ''] + ['- ' + message for message in result['errors']])
    (out / 'report.md').write_text('\n'.join(lines) + '\n', encoding='utf8')

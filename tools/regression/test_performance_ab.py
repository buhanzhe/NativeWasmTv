"""No devices required: exercise verdicts, replay and the raw Android result protocol."""
import csv
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import performance_ab as bench


def measurements():
    return [dict(device='android-4.4', case='cjs-hls', trial=n, version=version, phase='live',
                 firstMs=500, status='stable', watchMs=10050, playedMs=9950, maxGapMs=160,
                 maxBufferMs=0, readiness='frame-callback', backend='IjkMediaPlayer', width=640, height=360)
            for version in bench.VERSIONS for n in range(1, 11)]


class PerformanceTest(unittest.TestCase):
    def verdict(self, rows, errors=()):
        options = bench.arguments(['report', '--input', 'unused', '--device', 'android-4.4', '--case', 'cjs-hls'])
        return bench.score(rows, options.devices, options.cases, options, errors)['checks'][0]

    def test_tails_do_not_hide_behind_a_good_median(self):
        rows = measurements()
        rows[-1]['firstMs'] = 2000
        rows[-2]['firstMs'] = 1800
        result = self.verdict(rows)
        self.assertEqual(result['status'], 'FAIL')
        self.assertEqual(result['deltaMs'], 0)
        self.assertEqual(result['current']['p90'], 1800)

    def test_first_frame_is_not_enough(self):
        for failure in (dict(playedMs=1300), dict(maxGapMs=2600), dict(maxBufferMs=2250),
                        dict(error='decoder error'), dict(status='interrupted')):
            with self.subTest(failure=failure):
                rows = measurements()
                rows[-1].update(failure)
                result = self.verdict(rows)
                self.assertEqual(result['status'], 'FAIL')
                self.assertEqual(result['current']['starts'], 10)
                self.assertEqual(result['current']['stable'], 9)

    def test_missing_and_duplicate_pairs_cannot_pass(self):
        self.assertEqual(self.verdict(measurements()[:-1])['status'], 'INCOMPLETE')
        rows = measurements()
        rows[1]['watchMs'] = 1350
        rows[2].pop('playedMs')
        result = self.verdict(rows)
        self.assertEqual(result['status'], 'INCOMPLETE')
        self.assertEqual(result['baseline']['missing'], [3])
        with self.assertRaises(ValueError):
            self.verdict(rows + rows[-1:])

    def test_failures_cost_success_rate_but_do_not_pollute_latency(self):
        rows = measurements()
        rows[9]['firstMs'] = 30000
        rows[-1].update(firstMs=None, status='no-first-frame')
        result = self.verdict(rows)
        self.assertEqual(result['status'], 'FAIL')
        self.assertEqual(result['pairs'], 9)
        self.assertEqual(result['current']['successRate'], .9)
        self.assertEqual(result['baseline']['p90'], 500)

    def test_batch_needs_matching_runner_identity_and_completion(self):
        expected = bench.plan('http://127.0.0.1:1234', ['ku9-hls'], 1, 10000)
        sample = [dict(case=case['id'], round='1', package=bench.PACKAGES['baseline'],
                       versionName='1.8.2', status='stable') for case in expected]
        log = ''.join('INSTRUMENTATION_STATUS: stream=AB_CASE ' + json.dumps(row) +
                      '\r\r\nINSTRUMENTATION_STATUS_CODE: 0\r\r\n' for row in sample)
        log += 'INSTRUMENTATION_RESULT: stream=AB_COMPLETE=3\r\r\nINSTRUMENTATION_CODE: -1\r\r\n'
        args = expected, 1, 'baseline', '1.8.2'
        self.assertEqual(bench.parse_batch(log, *args), sample[1:2])
        for malformed in (log.replace('=3', '=2'), log.replace('ku9-hls', 'cjs-hls'),
                          log.replace('perf182', 'perfcurrent'), log.replace('CODE: -1', 'CODE: 0')):
            with self.assertRaises(ValueError):
                bench.parse_batch(malformed, *args)

    def test_offline_csv_exit_codes_and_legacy_aliases(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            path = directory / 'samples.csv'
            rows = measurements()
            for row in rows:
                row.update(phase='core', device='4.4.4', readiness='',
                           version='182' if row['version'] == 'baseline' else '183')
            for code, status in enumerate(('PASS', 'FAIL', 'INCOMPLETE')):
                if code == 1:
                    rows[-1]['maxGapMs'] = 4000
                elif code == 2:
                    rows.pop()
                with path.open('w', encoding='utf-8-sig', newline='') as stream:
                    writer = csv.DictWriter(stream, bench.FIELDS)
                    writer.writeheader()
                    writer.writerows(rows)
                out = directory / status
                result = subprocess.run([sys.executable, bench.HERE / 'performance_ab.py', 'report',
                                         '--device', 'android-4.4', '--case', 'cjs-hls', '--phase', 'core',
                                         '--input', path, '--output', out], capture_output=True, timeout=15)
                self.assertEqual(result.returncode, code, result.stderr)
                self.assertEqual(json.loads((out / 'report.json').read_text(encoding='utf8'))['status'], status)
                self.assertIn('CJS', (out / 'report.md').read_text(encoding='utf8'))


if __name__ == '__main__':
    unittest.main()

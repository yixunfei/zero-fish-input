"""Replay fixed touch gestures and collect numeric results from a disposable offline AVD."""

import argparse
import json
import math
import re
import subprocess
from collections import defaultdict
from pathlib import Path

from emulator_p0 import APP, IME, LATIN, require, sha
from first_chinese import verify_installed

TEST = APP + '.test'
RUNNER = TEST + '/androidx.test.runner.AndroidJUnitRunner'
SUITE = 'dev.zeroinput.ime.benchmark.PublicInputBenchmarkTest#replayFixedPublicEdits'
TAP_METRICS = ('frame', 'clickable', 'compose_reply', 'commit_reply',
               'compose_host', 'commit_host', 'clickable_to_frame', 'down_to_up')


class P2Device:
    def __init__(self, args):
        self.command = [args.adb, '-s', args.serial]
        self.name = self.adb('emu', 'avd', 'name').splitlines()[0].strip()
        require(args.serial.startswith('emulator-') and self.name == args.avd and
                self.name.startswith('ZeroInput_P2_'), 'Expected a dedicated P2 AVD')
        require(self.shell('getprop ro.kernel.qemu') == '1' and
                self.shell('getprop ro.build.version.sdk') == '29', 'Expected API 29 emulator')
        self.ensure_offline()

    def ensure_offline(self):
        require('Active default network: none' in self.shell('dumpsys connectivity'),
                'The guest must be offline')

    def binary(self, *args, timeout=90):
        result = subprocess.run(self.command + list(args), capture_output=True, timeout=timeout)
        require(result.returncode == 0, f'ADB {args[0]} failed ({result.returncode})')
        return result.stdout

    def adb(self, *args, **options):
        return self.binary(*args, **options).decode('utf-8', 'replace').strip()

    def shell(self, command, **options):
        return self.adb('shell', command, **options)


def collect(args):
    device = P2Device(args)
    args.out.mkdir()
    hashes = {APP: sha(args.app), TEST: sha(args.fixture)}
    write_json(args.out / 'identity.json', {
        'avd': device.name, 'sha256': hashes, 'host_order': args.profiles,
        'taps': args.taps, 'holds': args.holds, 'trace': args.trace,
    })
    for package, apk in ((APP, args.app), (TEST, args.fixture)):
        require('Success' in device.adb('install', '-r', '-t', str(apk)), 'APK install failed')
        verify_installed(device, package, hashes[package])
    device.shell('ime enable ' + IME)
    for profile in args.profiles:
        device.ensure_offline()
        device.shell('ime set ' + LATIN)
        device.shell('am force-stop ' + TEST)
        result = device.shell(
            f'am instrument -w -r -e class {SUITE} -e publicInputBenchmark true '
            f'-e publicInputHost {profile} -e publicInputTaps {args.taps} -e publicInputHolds {args.holds} '
            f'-e publicInputTrace {str(args.trace).lower()} {RUNNER}', timeout=540)
        (args.out / f'{profile}.log').write_text(result + '\n', encoding='utf-8')
        require('OK (1 test)' in result and 'INSTRUMENTATION_CODE: -1' in result,
                f'{profile} replay failed; see {args.out / (profile + ".log")}')
        config = rows(result, 'config', 1, 5)[0]
        require(config[:3] == [int(profile == 'slow'), args.taps, args.holds], 'Replay configuration mismatch')
        validated = {'fixture': config, 'chinese': rows(result, 'chinese', args.taps, 8),
                     'hold': rows(result, 'hold', args.holds, 21)}
        write_json(args.out / f'{profile}.json', validated)
        if args.trace:
            for kind in ('key', 'hold'):
                name = f'p2-{profile}-{kind}.trace'
                data = device.binary('exec-out', 'run-as', APP, 'cat', f'files/{name}')
                require(b'*end\n' in data and len(data) > 2048, 'Missing ART method trace')
                (args.out / name).write_bytes(data)
                device.shell(f'run-as {APP} rm files/{name}')
        print(f'{profile}: {args.taps} candidate commits, {args.holds} holds', flush=True)
    device.ensure_offline()


def rows(log, name, count, columns):
    values = [[int(item) for item in row.split(',')] for row in re.findall(
        r'(?m)^INSTRUMENTATION_STATUS: p2_' + name + r'=([0-9,]+)\r*$', log)]
    require(len(values) == count and all(len(row) == columns for row in values), f'Incomplete {name} sample')
    return values


def read_metrics(paths, profile):
    metrics = defaultdict(list)
    for path in paths:
        raw = json.loads((path / f'{profile}.json').read_text(encoding='utf-8'))
        for row in raw['chinese']:
            for metric, value in zip(TAP_METRICS, row, strict=True):
                metrics[metric].append(value)
            metrics['touch_down_to_frame'].append(row[0] + row[7])
        for first, sixth, edits, queries, *timings in raw['hold']:
            metrics['hold_first'].append(first)
            metrics['hold_sixth'].append(sixth)
            metrics['hold_spacing'].extend(timings[:5])
            metrics['lookup_host'].extend(timings[5:11])
            metrics['delete_host'].extend(timings[11:])
            metrics['edit_count'].append(edits)
            metrics['lookup_count'].append(queries)
    return metrics


def distribution(samples):
    values = sorted(samples)
    return {'n': len(values), 'min': values[0], 'p50': values[math.ceil(len(values) * .50) - 1],
            'p95': values[math.ceil(len(values) * .95) - 1],
            'p99': values[math.ceil(len(values) * .99) - 1], 'max': values[-1]}


def summary(args):
    blocks = {'baseline': args.baseline}
    if args.candidate:
        blocks['candidate'] = args.candidate
    report = {}
    for profile in ('fast', 'slow'):
        case = report[profile] = {}
        for phase, paths in blocks.items():
            case[phase] = {
                'pooled': {key: distribution(values) for key, values in read_metrics(paths, profile).items()},
                'blocks': {str(path): {key: distribution(values) for key, values in
                                       read_metrics([path], profile).items()} for path in paths},
            }
    write_json(args.out, report)


def write_json(path, value):
    with path.open('x', encoding='utf-8') as stream:
        json.dump(value, stream, indent=2)
        stream.write('\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    run = commands.add_parser('run')
    run.add_argument('--adb', default='adb')
    run.add_argument('--serial', required=True)
    run.add_argument('--avd', required=True)
    run.add_argument('--app', type=Path, required=True)
    run.add_argument('--fixture', type=Path, required=True)
    run.add_argument('--out', type=Path, required=True)
    run.add_argument('--profiles', choices=['slow', 'fast'], nargs='+', default=['fast', 'slow'])
    run.add_argument('--taps', type=int, default=40)
    run.add_argument('--holds', type=int, default=20)
    run.add_argument('--trace', action='store_true')
    report = commands.add_parser('summary')
    report.add_argument('--baseline', type=Path, nargs='+', required=True)
    report.add_argument('--candidate', type=Path, nargs='+')
    report.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    if args.command == 'run':
        require(len(set(args.profiles)) == len(args.profiles), 'Host profiles must be unique per block')
        collect(args)
    else:
        summary(args)


if __name__ == '__main__':
    main()

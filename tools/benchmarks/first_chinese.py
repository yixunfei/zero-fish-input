"""Pair first Chinese input on two app APKs using one external test fixture."""
import argparse
import json
import re
from pathlib import Path

from emulator_p0 import APP, IME, LATIN, Device, require, sha

TEST_APP = 'dev.zeroinput.ime.benchmark'
RUNNER = TEST_APP + '/.FirstChineseBenchmark'


class EntryIntervalError(RuntimeError):
    """The fixture did not request Chinese within the paired setup interval."""


def install(device, apk):
    require('Success' in device.adb('install', '-t', str(apk)), 'Install failed')


def verify_installed(device, package, expected):
    path = device.shell('pm path ' + package).removeprefix('package:')
    require(re.fullmatch(r'/data/app/[\w./=+\-]+/base\.apk', path), 'Unexpected APK path')
    require(device.shell('sha256sum ' + path).split()[0] == expected, 'Installed APK mismatch')


def sample(device, app_apk, app_hash, entry, trial):
    device.home()
    device.shell('ime set ' + LATIN)
    require('Success' in device.adb('uninstall', APP), 'Uninstall failed')
    install(device, app_apk)
    verify_installed(device, APP, app_hash)
    device.shell(f"settings put secure enabled_input_methods '{LATIN}:{IME};2051604481'")
    device.shell('ime set ' + LATIN)
    require(device.shell('settings get secure default_input_method') == LATIN, 'AOSP keyboard is not selected')
    require(not device.pid(), 'Fresh app was already running')
    result = device.shell(f'am instrument -w -e entry {entry} {RUNNER}', timeout=75)
    if 'Missed fixed entry interval' in result:
        raise EntryIntervalError(f'{entry} trial {trial} did not reach the scheduled request')
    require('INSTRUMENTATION_CODE: -1' in result, f'{entry} trial {trial} failed: {result}')
    fields = dict(re.findall(r'^INSTRUMENTATION_RESULT: (\w+)=([^\r\n]+)', result, re.M))
    row = {key: int(fields[key]) for key in ('key_ms', 'candidate_ms', 'commit_ms')}
    require(0 < row['key_ms'] <= row['candidate_ms'] <= row['commit_ms'], 'Invalid event order')
    if entry != 'direct':
        row['entry_gap_ms'] = int(fields['entry_gap_ms'])
        if not 8000 <= row['entry_gap_ms'] <= 8025:
            raise EntryIntervalError(f'{entry} trial {trial} missed the fixed interval: {row}')
    for key in ('verified_before_request', 'verified_after_commit'):
        require(fields[key] in ('yes', 'no'), 'Missing deployment verification state')
        row[key] = fields[key] == 'yes'
    return {'case': entry, 'trial': trial, **row}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--serial', required=True)
    parser.add_argument('--avd', required=True)
    parser.add_argument('--app', type=Path, required=True)
    parser.add_argument('--fixture', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--trials', type=int, default=5)
    parser.add_argument('--resume', action='store_true')
    parser.add_argument('--setup-retries', type=int, choices=range(3), default=0)
    args = parser.parse_args()
    require(1 <= args.trials <= 20, 'Unexpected sample count')
    device = Device(args)
    digests = {APP: sha(args.app), TEST_APP: sha(args.fixture)}
    verify_installed(device, TEST_APP, digests[TEST_APP])
    verify_installed(device, APP, digests[APP])
    header = {'avd': device.name, 'sha256': digests, 'trials_per_entry': args.trials}
    cases = ('direct', 'settings', 'ai')
    order = [(trial, cases[(trial - 1 + offset) % len(cases)])
             for trial in range(1, args.trials + 1) for offset in range(len(cases))]
    completed = 0
    if args.resume:
        recorded_header, *rows = [json.loads(line) for line in args.out.read_text(encoding='utf-8').splitlines()]
        require(recorded_header == header, 'Cannot resume with a changed APK or environment')
        require(not rows or rows[-1] != {'complete': True}, 'First-use run is already complete')
        require(len(rows) <= len(order) and
                [(row['trial'], row['case']) for row in rows] == order[:len(rows)],
                'Cannot resume an unordered run')
        completed = len(rows)
    with args.out.open('a' if args.resume else 'x', encoding='utf-8') as stream:
        def add(row):
            stream.write(json.dumps(row) + '\n')
            stream.flush()

        if not args.resume:
            add(header)
        for trial, entry in order[completed:]:
            for attempt in range(args.setup_retries + 1):
                try:
                    row = sample(device, args.app, digests[APP], entry, trial)
                    break
                except EntryIntervalError as error:
                    if attempt == args.setup_retries:
                        raise
                    print(error, flush=True)
            add(row)
            print(row, flush=True)
        add({'complete': True})


if __name__ == '__main__':
    main()

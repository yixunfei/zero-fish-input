"""Drive the public model interruption test on an isolated offline emulator."""

import argparse
from functools import partial
from pathlib import Path
from queue import Empty, Queue
import re
import subprocess
import sys
from threading import Thread
import time
from uuid import uuid4


PROJECT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(PROJECT / 'tools/lib'))
from gradle_apk import debug_apk, sha, verify_installed_apk

APP = 'dev.zeroinput.ime.debug'
RUNNER = APP + '.test/androidx.test.runner.AndroidJUnitRunner'
TEST = 'dev.zeroinput.ime.localmodel.LocalModelRangeReplayPlatformTest#'
CHECKPOINT = re.compile(r'^INSTRUMENTATION_STATUS: public_replacement_bytes_before_process_stop=(\d+)')


def device(adb, *args):
    return subprocess.run(adb + list(args), check=True, timeout=30, capture_output=True, encoding='utf-8').stdout


def instrument(adb, session, case):
    return adb + ['shell', 'am', 'instrument', '-w', '-r', '-e', 'class', TEST + case,
                  '-e', 'publicModelInterruptionSession', session, RUNNER]


def stop_at_checkpoint(adb, probe, events):
    deadline = time.monotonic() + 95
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise RuntimeError('The Android test did not reach the transfer checkpoint')
        try:
            line = events.get(timeout=remaining)
        except Empty as failure:
            raise RuntimeError('The Android test did not reach the transfer checkpoint') from failure
        if line is None or probe.poll() is not None:
            raise RuntimeError('The Android test exited before the interruption checkpoint')
        match = CHECKPOINT.match(line)
        if match:
            if int(match.group(1)) != 8 * 1024 * 1024:
                raise RuntimeError('The replacement did not reach the expected public range')
            device(adb, 'shell', 'am', 'force-stop', APP)
            state = subprocess.run(adb + ['shell', 'pidof', APP], capture_output=True, timeout=10)
            if state.stdout.strip():
                raise RuntimeError('The initial Android app process is still running')
            print(f'Interrupted at {match.group(1)} bytes.', flush=True)
            return


def interrupt(adb, session, logs):
    events = Queue()
    with (logs / 'interruption-first-process.log').open('w', encoding='utf-8', newline='\n') as log:
        probe = subprocess.Popen(instrument(adb, session, 'pauseReplacementDuringAReviewedRangeReplay'),
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding='utf-8')

        def collect():
            for line in probe.stdout:
                log.write(line)
                log.flush()
                events.put(line)
            events.put(None)

        reader = Thread(target=collect, name='public-transfer-test-output')
        reader.start()
        try:
            stop_at_checkpoint(adb, probe, events)
        finally:
            try:
                probe.wait(timeout=15)
            except subprocess.TimeoutExpired:
                try:
                    device(adb, 'shell', 'am', 'force-stop', APP)
                finally:
                    probe.terminate()
                    probe.wait(timeout=10)
            finally:
                reader.join(timeout=5)
                if reader.is_alive():
                    raise RuntimeError('The previous instrumentation output is still active')
                probe.stdout.close()


def main(serial, logs):
    if not re.fullmatch(r'emulator-\d+', serial):
        raise ValueError('Select the isolated Android emulator by serial')
    adb = ['adb', '-s', serial]
    if 'Active default network: none' not in device(adb, 'shell', 'dumpsys', 'connectivity'):
        raise RuntimeError('The test requires an offline emulator')
    run = partial(device, adb)
    abi = run('shell', 'getprop', 'ro.product.cpu.abi').strip()
    app_digest = sha(debug_apk(PROJECT, 'debug', abi))
    verify_installed_apk(run, APP, app_digest)
    test_apk = debug_apk(PROJECT, 'debugAndroidTest')
    expected = sha(test_apk)
    if 'Success' not in run('install', '-r', '-t', str(test_apk)):
        raise RuntimeError('Could not install the test-only Android package')
    verify_installed_apk(run, APP + '.test', expected)
    logs.mkdir(parents=True, exist_ok=True)
    session = uuid4().hex
    interrupt(adb, session, logs)
    result = subprocess.run(instrument(adb, session, 'restartRecoversVerifiedSpeechAndCanRetryReplacement'),
                            capture_output=True, encoding='utf-8', timeout=125)
    (logs / 'interruption-restarted-process.log').write_text(result.stdout + result.stderr, encoding='utf-8')
    if result.returncode != 0 or 'OK (1 test)' not in result.stdout:
        raise RuntimeError('Restarted Android process failed recovery or inference')
    verify_installed_apk(run, APP, app_digest)
    verify_installed_apk(run, APP + '.test', expected)
    print('The new process preserved the verified model, transcribed the public sample, and completed retry.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('serial')
    parser.add_argument('logs', type=Path)
    args = parser.parse_args()
    main(args.serial, args.logs)

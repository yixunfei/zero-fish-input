"""Measure public fixtures on a disposable Android 10 P0 AVD. Run from the repo root."""
import argparse
import json
import re
import subprocess
import sys
import time
from pathlib import Path
from xml.etree import ElementTree

PROJECT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(PROJECT / 'tools/lib'))
from gradle_apk import debug_apk, sha, verify_installed_apk

APP = 'dev.zeroinput.ime.debug'
IME = APP + '/dev.zeroinput.ime.ZeroInputService'
LATIN = 'com.android.inputmethod.latin/.LatinIME'
FIXTURE = APP + '.test/dev.zeroinput.ime.ai.page.ExternalPageFixture'
SETTINGS = APP + '/dev.zeroinput.ime.settings.MainActivity'
AI = APP + '/dev.zeroinput.ime.ai.AiAssistantLauncherActivity'
CLOCK = time.perf_counter


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


class Device:
    def __init__(self, args):
        self.command = [args.adb, '-s', args.serial]
        name = self.adb('emu', 'avd', 'name').splitlines()[0].strip()
        require(args.serial.startswith('emulator-') and name == args.avd and
                name.startswith('ZeroInput_P0_'), 'A dedicated P0 emulator is required')
        require(self.shell('getprop ro.kernel.qemu') == '1' and
                self.shell('getprop ro.build.version.sdk') == '29', 'Expected API 29 emulator')
        self.name = name

    def adb(self, *args, timeout=75):
        proc = subprocess.run(self.command + list(args), capture_output=True, timeout=timeout)
        require(proc.returncode == 0, f'ADB operation failed ({args[0]}, exit {proc.returncode})')
        return proc.stdout.decode('utf-8', 'replace').strip()

    def shell(self, cmd, **options):
        return self.adb('shell', cmd, **options)

    def pid(self):
        return self.shell('pidof ' + APP + ' || true')

    def home(self):
        self.shell('input keyevent KEYCODE_HOME')
        until(lambda: 'com.android.launcher3/' in self.resumed())

    def resumed(self):
        return self.shell('dumpsys activity activities | grep -m1 mResumedActivity')

    def start(self, component):
        intent = '' if component == FIXTURE else '-a android.intent.action.MAIN -c android.intent.category.LAUNCHER '
        out = self.shell('am start -W ' + intent + '-n ' + component)
        require('Status: ok' in out, 'Activity launch did not complete')
        return out

    def drawn(self, package):
        dump = self.shell('dumpsys window windows')
        blocks = re.split(r'(?m)^\s*Window #\d+ ', dump)
        return any(' InputMethod}:' in block.split('\n', 1)[0] and
                   'package=' + package + ' ' in block and 'Surface: shown=true' in block and
                   'mDrawState=HAS_DRAWN' in block and 'isOnScreen=true' in block for block in blocks)

    def memory(self):
        dump = self.shell('dumpsys meminfo ' + APP)
        fields = {key: int(re.search(r'(?m)^\s*' + field + r':\s+(\d+)', dump)[1])
                  for key, field in [('pss_kib', 'TOTAL'), ('java_private_kib', 'Java Heap'),
                                     ('native_private_kib', 'Native Heap')]}
        for key, label in [('java_heap_alloc_kib', 'Dalvik Heap'), ('native_heap_alloc_kib', 'Native Heap')]:
            row = next((line for line in dump.splitlines() if line.lstrip().startswith(label + ' ')), None)
            require(row is not None, 'Missing heap allocation counters')
            fields[key] = int(row.split()[-2])
        pid = self.pid()
        require(pid.isdigit(), 'Expected one live process')
        status = self.shell(f'run-as {APP} cat /proc/{pid}/status')
        fields['threads'] = int(re.search(r'(?m)^Threads:\s+(\d+)', status)[1])
        return fields

    def language(self):
        path = 'shared_prefs/zeroinput-settings.xml'
        prefs = self.shell(f'run-as {APP} cat {path} 2>/dev/null || true')
        if not prefs:
            require(self.shell(f'run-as {APP} test -e {path} && echo present || echo absent') == 'absent',
                    'Could not read language preference')
            return 'CHINESE'
        return ElementTree.fromstring(prefs).findtext("*[@name='keyboard.language']", 'CHINESE')

    def cpu_ticks(self, pid):
        # Linux stat fields 14 and 15 follow pid, comm and fields 3..13.
        fields = self.shell(f'run-as {APP} cat /proc/{pid}/stat').rsplit(')', 1)[1].split()
        return int(fields[11]) + int(fields[12])


def until(condition, timeout=12, pause=.025):
    end = CLOCK() + timeout
    while not condition():
        if CLOCK() >= end:
            raise RuntimeError('Timed out waiting for ' + condition.__code__.co_name)
        time.sleep(pause)


def elapsed(start):
    return round((CLOCK() - start) * 1000, 2)


def deployment(d, add, apk, digest):
    for i in range(5):
        d.home()
        require('Success' in d.adb('uninstall', APP), 'Uninstall failed')
        require('Success' in d.adb('install', '-t', str(apk)), 'Install failed')
        verify_installed_apk(d.adb, APP, digest)
        require(not d.pid(), 'Fresh app already running')
        marker = f'run-as {APP} sh -c "test -s no_backup/rime/verified-generation"'
        ready = lambda: d.shell(marker + ' && echo ready || echo pending') == 'ready'
        require(not ready(), 'Fresh app already has a verified deployment')
        start = CLOCK()
        launch = d.start(SETTINGS)
        until(ready, timeout=120, pause=.075)
        total = elapsed(start)
        require('LaunchState: COLD' in launch, 'Expected cold launch')
        kib = int(d.shell(f'run-as {APP} du -sk no_backup/rime').split()[0])
        add({'case': 'fresh_install', 'trial': i + 1, 'ms': total, 'rime_disk_kib': kib,
             'activity_ms': int(re.search(r'TotalTime: (\d+)', launch)[1]), **d.memory()})


def activity_pair(d, add, name, component, index):
    d.home()
    d.shell('ime set ' + LATIN)
    d.shell('am force-stop ' + APP)
    require(not d.pid(), 'Cold activity process was alive')
    expected = component.replace('AiAssistantLauncherActivity', 'AiAssistantActivity')
    for mode in ('cold', 'hot'):
        launch = d.start(component)
        require(expected in d.resumed(), 'Wrong resumed activity')
        now_pid = d.pid()
        if mode == 'cold':
            require(now_pid.isdigit(), 'Missing newly launched activity process')
            cold_pid = now_pid
        else:
            require(now_pid == cold_pid, 'Hot activity process changed')
        add({'case': name + '_' + mode, 'trial': index, 'ms': int(re.search(r'TotalTime: (\d+)', launch)[1]),
             'wait_ms': int(re.search(r'WaitTime: (\d+)', launch)[1]),
             'launch_state': re.search(r'LaunchState: (\w+)', launch)[1]})
        d.home()
        time.sleep(.35)


def keyboard_pair(d, add, language, index):
    subtype = 2051604481 if language == 'CHINESE' else 2051604482
    d.shell('ime set ' + LATIN)
    d.start(FIXTURE)
    until(lambda: d.drawn('com.android.inputmethod.latin'))
    d.shell('am force-stop ' + APP)
    require(not d.pid(), 'Cold IME process was alive')
    d.shell(f"settings put secure enabled_input_methods '{LATIN}:{IME};{subtype}'")
    start = CLOCK()
    d.shell('ime set ' + IME)
    until(lambda: d.drawn(APP))
    cold = elapsed(start)
    require(d.language() == language and FIXTURE in d.resumed(), 'Cold editor or language mismatch')
    cold_pid = d.pid()
    add({'case': language.lower() + '_cold_select', 'trial': index, 'ms': cold})
    d.home()
    until(lambda: not d.drawn(APP))
    time.sleep(.35)
    start = CLOCK()
    d.start(FIXTURE)
    until(lambda: d.drawn(APP))
    hot = elapsed(start)
    require(d.pid() == cold_pid and d.language() == language and FIXTURE in d.resumed(),
            'Hot editor, process or language mismatch')
    add({'case': language.lower() + '_hot_reopen', 'trial': index, 'ms': hot})


def entrances(d, add):
    for i in range(20):
        activities = [('settings', SETTINGS), ('ai', AI)]
        languages = ['CHINESE', 'ENGLISH']
        if i % 2:
            activities.reverse()
            languages.reverse()
        for name, component in activities:
            activity_pair(d, add, name, component, i + 1)
        for language in languages:
            keyboard_pair(d, add, language, i + 1)
        print('Completed entry block', i + 1, flush=True)


def inputs(d, add):
    d.home()
    d.shell('ime set ' + LATIN)
    d.shell(f"settings put secure enabled_input_methods '{LATIN}:{IME};2051604481'")
    runner = APP + '.test/androidx.test.runner.AndroidJUnitRunner'
    test = 'dev.zeroinput.ime.InputPipelineTest#realInputWindowLatencyUsesOnlyPublicFixtures'
    result = d.shell(f'am instrument -w -r -e publicKeyRounds 60 -e class {test} {runner}', timeout=300)
    require('OK (1 test)' in result and 'INSTRUMENTATION_CODE: -1' in result, 'Input pipeline test failed: ' +
            '\n'.join(v for v in result.splitlines() if 'AssertionError' in v or 'Exception:' in v)[:360])
    for key in ('dispatch', 'editor', 'frame'):
        batches = re.findall(r'INSTRUMENTATION_STATUS: ' + key + r'_samples_us=([\d,]+)', result)
        samples = [int(item) for batch in batches for item in batch.split(',')]
        require(len(samples) == 60 * len('nihaozhongguoshijie'), 'Incomplete input samples')
        add({'case': key, 'unit': 'us', 'values': samples})


def engine(d, add):
    d.home()
    d.shell('ime set ' + LATIN)
    runner = APP + '.test/androidx.test.runner.AndroidJUnitRunner'
    result = d.shell(f'am instrument -w -r -e class dev.zeroinput.ime.InputLatencyTest {runner}', timeout=180)
    cases = ('latency', 'strict', 'layout', 'mixed_layout')
    require(f'OK ({len(cases)} tests)' in result and 'INSTRUMENTATION_CODE: -1' in result, 'Component latency tests failed')
    for key in cases:
        def field(suffix):
            return int(re.search(r'INSTRUMENTATION_STATUS: ' + key + '_' + suffix + r'=(\d+)', result)[1])
        add({'case': key, 'unit': 'us', 'n': 80 if key in ('layout', 'mixed_layout') else field('samples'),
             'p50': field('p50_us'), 'p95': field('p95_us')})


def memory(d, add):
    d.home()
    d.shell('ime set ' + LATIN)
    for i in range(5):
        for name, component in [('settings', SETTINGS), ('ai', AI)]:
            d.shell('am force-stop ' + APP)
            d.start(component)
            time.sleep(5)
            add({'case': 'memory_' + name, 'trial': i + 1, **d.memory()})
            d.home()
        keyboard_pair(d, lambda unused: None, 'CHINESE', 0)
        time.sleep(5)
        add({'case': 'memory_keyboard', 'trial': i + 1, **d.memory()})
        d.home()
    pid = d.pid()
    until(lambda: not d.drawn(APP))
    ticks_per_second = int(d.shell('getconf CLK_TCK'))
    ticks = d.cpu_ticks(pid)
    start = CLOCK()
    time.sleep(300)
    require(d.pid() == pid, 'Hidden keyboard process changed')
    cpu_ms = (d.cpu_ticks(pid) - ticks) * 1000 / ticks_per_second
    add({'case': 'memory_hidden_5min', 'interval_ms': elapsed(start), 'process_cpu_ms': cpu_ms,
         'clock_ticks_per_second': ticks_per_second, **d.memory()})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--serial', required=True)
    parser.add_argument('--avd', required=True)
    parser.add_argument('--out', type=Path, required=True)
    stages = {'entrances': entrances, 'inputs': inputs, 'engine': engine, 'memory': memory}
    parser.add_argument('stage', choices=['deployment', *stages])
    args = parser.parse_args()
    debug = debug_apk(PROJECT, 'debug', 'x86_64')
    test = debug_apk(PROJECT, 'debugAndroidTest')
    device = Device(args)
    digests = {}
    for pkg, apk in [(APP, debug), (APP + '.test', test)]:
        digests[pkg] = sha(apk)
        verify_installed_apk(device.adb, pkg, digests[pkg])
    args.out.parent.mkdir(parents=True, exist_ok=True)
    with args.out.open('x', encoding='utf-8') as stream:
        def add(row):
            stream.write(json.dumps(row) + '\n')
            stream.flush()
        add({'avd': device.name, 'stage': args.stage, 'sha256': digests})
        if args.stage == 'deployment':
            deployment(device, add, debug, digests[APP])
        else:
            stages[args.stage](device, add)
        for pkg, digest in digests.items():
            verify_installed_apk(device.adb, pkg, digest)
        add({'complete': True})


if __name__ == '__main__':
    main()

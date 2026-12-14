"""Replay one fixed public Mandarin carrier on the host or a dedicated offline Android device."""

import argparse
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import re
import secrets
import subprocess
import sys
from threading import Timer
from time import monotonic_ns

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import context_question_reference as context
import context_trace as trace


MODEL = 'ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a'
ARCH = {'arm64-v8a': 183, 'x86_64': 62}
PROBE_TIMEOUT_SECONDS = 1800

# Captured from the single-thread probe, before filtering the 64 ordinary candidates.
HOST_BATCH_DIGESTS = {
    trace.CARRIER: '3f344803533ea4a31939a29c87396757ad8867787e2e004705cdc59aa515d8d7',
    trace.DRAWING_CARRIER: 'ad36421b1f416d531690611d9cfe7905d552f40910b4d9e908f0f9e0c04a93c5',
    trace.BOTANICAL_CARRIER: '087ec5ac0fe5db55b4c847a4ca40a5e9ca842aca6cf47d19b620ee010ab81d8c',
}


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def oracle(classpath, operation, data, *, drawing=False):
    target = 'PublicCompact' if drawing else 'PublicContext'
    result = subprocess.run(['java', '-cp', classpath, target, operation], input=data,
                            capture_output=True, timeout=60)
    if result.returncode or len(result.stdout) != 32:
        raise ValueError('Public JVM credential check failed')
    return result.stdout


def verify(records, classpath, *, drawing=False, botanical=False):
    compact = drawing or botanical
    return trace.verify(records, lambda salt: oracle(classpath, 'derive', salt, drawing=compact),
                        lambda envelope: oracle(classpath, 'check', envelope, drawing=compact),
                        drawing=drawing, botanical=botanical)


class Probe:
    plain_profile = context.QWEN_BASE

    def __init__(self, process):
        self.process = process
        self.tokens = {}
        self.pieces = {}
        self.batch_ms = []

    def send(self, command):
        self.process.stdin.write(command.encode('ascii') + b'\n')
        self.process.stdin.flush()

    def receive(self):
        line = self.process.stdout.readline(32774)
        if not line.endswith(b'\n'):
            raise ValueError('Incomplete public probe response')
        return line.decode('ascii').split()

    def request(self, command):
        self.send(command)
        result = self.receive()
        if not result or result[0] != 'OK':
            raise ValueError('Public probe command failed')
        return result[1:]

    def tokenize(self, text):
        return self.tokenize_raw(text.encode())

    def tokenize_raw(self, raw):
        if raw not in self.tokens:
            self.tokens[raw] = tuple(map(int, self.request('T ' + raw.hex())))
        return self.tokens[raw]

    def trusted(self, text):
        if text not in (context.SYSTEM, context.USER, context.ASSISTANT):
            raise ValueError('Unknown role delimiter')
        return tuple(map(int, self.request('S ' + text.encode().hex())))

    def render(self, tokens):
        return self.render_raw(tuple(tokens)).decode()

    def render_raw(self, tokens):
        if tokens not in self.pieces:
            self.pieces[tokens] = bytes.fromhex(''.join(self.request('R ' + ' '.join(map(str, tokens)))))
        return self.pieces[tokens]

    def raw_prediction(self, tokens):
        return self.request('P ' + ' '.join(map(str, tokens)))

    def replay_rows(self, first, tokens):
        self.send(f'B batch32 {first} ' + ' '.join(map(str, tokens)))
        # Consume the complete batch before conditioning requests token pieces over this pipe.
        rows = []
        for index in range(first, len(tokens)):
            fields = self.receive()
            if fields[:3] != ['ROW', str(index), 'OK']:
                raise ValueError('Missing or reordered public prediction')
            rows.append(fields[3:])
        end = self.receive()
        if (len(end) != 2 or end[0] != 'DONE' or not re.fullmatch(r'0|[1-9][0-9]{0,6}', end[1])
                or int(end[1]) > PROBE_TIMEOUT_SECONDS * 1000):
            raise ValueError('Invalid public batch duration')
        self.batch_ms.append(int(end[1]))
        return rows


class HostReplay(Probe):
    """Hash canonical batches in order. Timing and process identifiers are excluded."""

    def __init__(self, process):
        super().__init__(process)
        self._batches = hashlib.sha256(b'[')

    def replay_rows(self, first, tokens):
        rows = super().replay_rows(first, tokens)
        if len(self.batch_ms) > 1:
            self._batches.update(b',')
        self._batches.update(json.dumps([first, tokens, rows], separators=(',', ':')).encode('ascii'))
        return rows

    def raw_digest(self):
        digest = self._batches.copy()
        digest.update(b']')
        return digest.hexdigest()


def check_model(model):
    if model.stat().st_size != 396705472 or digest(model) != MODEL:
        raise ValueError('Expected the approved public Qwen3-0.6B Q4_K_M file')


def checked_files(abi, probe, model):
    check_model(model)
    with probe.open('rb') as source:
        elf = source.read(20)
    if (abi not in ARCH or len(elf) != 20 or elf[:6] != b'\x7fELF\x02\x01'
            or int.from_bytes(elf[18:20], 'little') != ARCH[abi]):
        raise ValueError('Build the public reference probe for this Android ABI')


def require_offline(status):
    networks = [line.strip() for line in status.splitlines() if line.strip().startswith('Active default network:')]
    if networks != ['Active default network: none']:
        raise ValueError('Confirm offline status on a supported dedicated test device')


def offline_android(serial):
    if not re.fullmatch(r'[a-zA-Z0-9_.-]+', serial):
        raise ValueError('Use the serial of a dedicated USB device or emulator')
    adb = ['adb', '-s', serial]

    def run(*args):
        result = subprocess.run(adb + list(args), capture_output=True, timeout=180)
        if result.returncode:
            raise RuntimeError('Android test command failed')
        return result.stdout.decode().strip()

    abi = run('shell', 'getprop', 'ro.product.cpu.abi')
    require_offline(run('shell', 'dumpsys', 'connectivity'))
    return abi, adb, run


def check_android(serial, probe, model):
    device = offline_android(serial)
    checked_files(device[0], probe, model)
    return device


def stage_android(serial, probe, model, *, art=None):
    return _stage(check_android(serial, probe, model), probe, model, art)


def stage_synthetic(serial, dex, apk):
    return _stage(offline_android(serial), None, None, (dex, apk, None))


@contextmanager
def _stage(device, probe, model, art):
    abi, adb, run = device
    directory = '/data/local/tmp/zi-context-' + secrets.token_hex(12)
    executable = directory + '/probe'
    files = [] if probe is None else [(probe, executable, digest(probe)), (model, directory + '/public.gguf', MODEL)]
    if art is not None:
        dex, apk, carrier = art
        for name, path in (('classes.dex', dex), ('app.apk', apk)):
            files.append((path, directory + '/' + name, digest(path)))
        if carrier is not None:
            files.append((carrier, directory + '/carrier.txt', digest(carrier)))
    run('shell', 'mkdir', '-m', '700', directory)
    try:
        for path, remote, expected in files:
            run('push', str(path.resolve()), remote)
            if run('shell', 'sha256sum', remote).split() != [expected, remote]:
                raise ValueError('Public device file mismatch')
        if probe is not None:
            run('shell', 'chmod', '700', executable)
        if art is not None:
            run('shell', 'chmod', '400', directory + '/classes.dex', directory + '/app.apk')
        yield abi, adb, directory
        require_offline(run('shell', 'dumpsys', 'connectivity'))
    finally:
        run('shell', 'rm', '-f', *(remote for _, remote, _ in files))
        run('shell', 'rmdir', directory)


@contextmanager
def open_probe(command, reader_type=Probe, *, timeout=PROBE_TIMEOUT_SECONDS):
    with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as process:
        deadline = Timer(timeout, process.kill)
        deadline.start()
        try:
            reader = reader_type(process)
            yield reader
            reader.send('Q')
            if process.wait(timeout=20):
                raise RuntimeError('Public probe did not exit cleanly')
        finally:
            deadline.cancel()
            if process.poll() is None:
                process.kill()


@contextmanager
def android_probe(serial, probe, model):
    with stage_android(serial, probe, model) as (abi, adb, directory):
        with open_probe(adb + ['shell', '-T', directory + '/probe', directory + '/public.gguf']) as reader:
            yield abi, reader


@contextmanager
def host_probe(threads, probe, model, carrier_digest):
    """Check each unfiltered prediction, including unused alternatives, before authentication."""
    expected = HOST_BATCH_DIGESTS.get(carrier_digest)
    if not expected or threads not in (1, 4):
        raise ValueError('Expected a frozen public host vector and a supported thread count')
    check_model(model)
    command = [probe.resolve(), model.resolve()]
    if threads == 4:
        command.append('--replay-four')
    with open_probe(command, HostReplay) as reader:
        yield 'host', reader
        if reader.raw_digest() != expected:
            raise ValueError('Raw public predictions differ from the single-thread reference')


def collect(reader, visible, *, botanical=False):
    records = []
    target = 'host' if isinstance(reader, HostReplay) else 'device'
    for index, section in enumerate(visible, 1):
        records.append(trace.capture_section(reader, section, botanical=botanical))
        if len(reader.batch_ms) != index:
            raise ValueError('Expected one prediction batch per public section')
        print(f'Completed section {index}/{len(visible)} ({target} batch {reader.batch_ms[-1]} ms)',
              file=sys.stderr, flush=True)
    return records


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument('--serial')
    target.add_argument('--host-threads', type=int, choices=(1, 4), help='Host batch replay only')
    parser.add_argument('--probe', type=Path, required=True)
    parser.add_argument('--model', type=Path, required=True)
    parser.add_argument('--carrier', type=Path, required=True)
    parser.add_argument('--classpath', required=True)
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--drawing', action='store_true', help='Select only the compact public drawing questions')
    group.add_argument('--botanical', action='store_true', help='Select only the one-paragraph botanical questions')
    args = parser.parse_args()
    with args.carrier.open('rb') as source:
        raw = source.read(6612)
    visible = trace.public_sections(raw, drawing=args.drawing, botanical=args.botanical)
    started = monotonic_ns()
    session = (android_probe(args.serial, args.probe, args.model) if args.serial is not None else
               host_probe(args.host_threads, args.probe, args.model, hashlib.sha256(raw).hexdigest()))
    with session as (abi, reader):
        records = collect(reader, visible, botanical=args.botanical)
    report = verify(records, args.classpath, drawing=args.drawing, botanical=args.botanical)
    if args.host_threads is not None:
        report.update(batch_threads=args.host_threads, raw_sha256=reader.raw_digest())
    total_ms = (monotonic_ns() - started) // 1_000_000
    print(f'Prediction batches {sum(reader.batch_ms)} ms, whole check {total_ms} ms', file=sys.stderr, flush=True)
    print(json.dumps(dict(abi=abi, probe_sha256=digest(args.probe), **report)))


if __name__ == '__main__':
    main()

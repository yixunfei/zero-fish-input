"""Replay one fixed public Mandarin carrier on a dedicated, offline Android test device."""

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

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import context_question_reference as context
import context_trace as trace


MODEL = 'ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a'
ARCH = {'arm64-v8a': 183, 'x86_64': 62}


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def oracle(classpath, operation, data, *, drawing=False):
    target = 'PublicCompact' if drawing else 'PublicContext'
    args = ['25'] if drawing and operation == 'check' else []
    result = subprocess.run(['java', '-cp', classpath, target, operation, *args], input=data,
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
        if len(end) != 2 or end[0] != 'DONE' or not end[1].isdigit():
            raise ValueError('Unexpected public prediction count')
        return rows


def checked_files(abi, probe, model):
    if model.stat().st_size != 396705472 or digest(model) != MODEL:
        raise ValueError('Expected the approved public Qwen3-0.6B Q4_K_M file')
    with probe.open('rb') as source:
        elf = source.read(20)
    if (abi not in ARCH or len(elf) != 20 or elf[:6] != b'\x7fELF\x02\x01'
            or int.from_bytes(elf[18:20], 'little') != ARCH[abi]):
        raise ValueError('Build the public reference probe for this Android ABI')


@contextmanager
def android_probe(serial, probe, model):
    if not re.fullmatch(r'[a-zA-Z0-9_.-]+', serial):
        raise ValueError('Use the serial of a dedicated USB device or emulator')
    adb = ['adb', '-s', serial]

    def run(*args):
        result = subprocess.run(adb + list(args), capture_output=True, timeout=180)
        if result.returncode:
            raise RuntimeError('Android test command failed')
        return result.stdout.decode().strip()

    abi = run('shell', 'getprop', 'ro.product.cpu.abi')
    checked_files(abi, probe, model)
    if 'Active default network: none' not in run('shell', 'dumpsys', 'connectivity'):
        raise ValueError('Confirm offline status on a supported dedicated test device')
    directory = '/data/local/tmp/zi-context-' + secrets.token_hex(12)
    executable, weights = directory + '/probe', directory + '/public.gguf'
    run('shell', 'mkdir', '-m', '700', directory)
    try:
        for path, remote, expected in ((probe, executable, digest(probe)), (model, weights, MODEL)):
            run('push', str(path.resolve()), remote)
            if run('shell', 'sha256sum', remote).split() != [expected, remote]:
                raise ValueError('Public device file mismatch')
        run('shell', 'chmod', '700', executable)
        with subprocess.Popen(adb + ['shell', '-T', executable, weights],
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE) as process:
            deadline = Timer(1800, process.kill)
            deadline.start()
            try:
                reader = Probe(process)
                yield abi, reader
                reader.send('Q')
                if process.wait(timeout=20):
                    raise RuntimeError('Public probe did not exit cleanly')
            finally:
                deadline.cancel()
                if process.poll() is None:
                    process.kill()
    finally:
        run('shell', 'rm', '-f', executable, weights)
        run('shell', 'rmdir', directory)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--probe', type=Path, required=True)
    parser.add_argument('--model', type=Path, required=True)
    parser.add_argument('--carrier', type=Path, required=True)
    parser.add_argument('--classpath', required=True)
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--drawing', action='store_true', help='Select only the compact public drawing questions')
    group.add_argument('--botanical', action='store_true', help='Select only the one-paragraph botanical questions')
    args = parser.parse_args()
    with args.carrier.open('rb') as source:
        visible = trace.public_sections(source.read(6612), drawing=args.drawing, botanical=args.botanical)
    records = []
    with android_probe(args.serial, args.probe, args.model) as (abi, reader):
        for section in visible:
            records.append(trace.capture_section(reader, section, botanical=args.botanical))
            print(f'Completed section {len(records)}/{len(visible)}', file=sys.stderr, flush=True)
    report = verify(records, args.classpath, drawing=args.drawing, botanical=args.botanical)
    print(json.dumps(dict(abi=abi, probe_sha256=digest(args.probe), **report)))


if __name__ == '__main__':
    main()

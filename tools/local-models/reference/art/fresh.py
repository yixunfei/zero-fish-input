"""Judge a public trial in separate JVMs or on two dedicated offline Android devices."""
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
from time import monotonic_ns

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1]))
from reference.art.build_fresh import dependencies, check_reader
from reference.replay import check_android, check_model, digest, stage_android, PROBE_TIMEOUT_SECONDS


def request(key, text, payload=None, mode=0):
    if (len(key) != 16 or not 0 < len(text) <= 16384
            or (payload is None and mode != 0)
            or (payload is not None and (not 1 <= len(payload) <= 156 or mode not in (0, 1, 2, 3)))):
        raise ValueError('Invalid trial request')
    fields = b'' if payload is None else bytes([mode, len(payload)]) + payload
    return key + fields + len(text).to_bytes(2, 'big') + text


def execute(command, data, cwd, expected=0):
    start = monotonic_ns()
    result = subprocess.run(command, cwd=cwd, input=data, capture_output=True, timeout=PROBE_TIMEOUT_SECONDS)
    elapsed = (monotonic_ns() - start) // 1_000_000
    timings = {}
    for line in (result.stderr or b'').splitlines():
        timing = re.fullmatch(rb'trial-ms (prepare|seal|generate|selfcheck|recover) ([0-9]{1,8})', line)
        if timing:
            timings[timing[1].decode()] = int(timing[2])
    if timings:
        print(json.dumps(dict(phase_ms=timings)), flush=True)
    if result.returncode and result.stdout:
        raise ValueError('Output on failed trial')
    if result.returncode == 5:
        print(json.dumps(dict(expired=1, elapsed_ms=elapsed)), flush=True)
        raise TimeoutError(f'Workspace expired after {elapsed} ms without output')
    if result.returncode != expected:
        raise RuntimeError(f'Expected trial exit {expected}, got {result.returncode} after {elapsed} ms')
    if expected:
        return b'', elapsed
    if len(result.stdout) > 32770:
        raise ValueError('Oversized trial result')
    raw = bytes.fromhex(result.stdout.decode('ascii'))
    exact = raw.hex().encode('ascii')
    if not 0 < len(raw) <= 16384 or result.stdout not in (exact+b'\n', exact+b'\r\n'):
        raise ValueError('Noncanonical trial result')
    return raw, elapsed


def run(args):
    root = args.build.resolve()
    model, probe = args.model.resolve(), args.probe.resolve()
    android = bool(args.apk)
    if android:
        if not args.sender or not args.reader or args.sender == args.reader:
            raise ValueError('Use distinct dedicated offline devices')
        for serial in (args.reader, args.sender):
            check_android(serial, probe, model)
        reader = (root / 'reader/classes.dex').read_bytes()
    else:
        if args.sender or args.reader:
            raise ValueError('Pass the debug APK for Android trials')
        check_model(model)
        reader = b''.join(f.read_bytes() for f in sorted((root / 'reader').glob('*.class')))
    check_reader(reader)
    print(json.dumps(dict(reader_sha256=hashlib.sha256(reader).hexdigest(), probe=digest(probe),
                          android=android, workspace=args.workspace)), flush=True)
    cp = dependencies() if not android else None

    flags = ['--workspace'] if args.workspace else []

    def invoke(role, data, expected=0):
        name = 'Fresh' + role.title()
        if android:
            serial = args.reader if role == 'reader' else args.sender
            art = (root / role / 'classes.dex', args.apk, None)
            with stage_android(serial, probe, model, art=art) as (_, adb, directory):
                cmd = f'cd {directory} && dalvikvm -Xmx512m -cp classes.dex:app.apk {name}'
                if args.workspace:
                    cmd += ' --workspace'
                return execute(adb + ['shell', '-T', cmd], data.hex().encode('ascii'), None, expected)
        command = ['java', '-Xmx512m', '-cp', str(root / role) + os.pathsep + cp, name, probe, model, *flags]
        with tempfile.TemporaryDirectory(dir=root) as cwd:
            return execute(command, data, cwd, expected)

    judge(invoke, args.scene, args.size, args.negative, args.reuse)


def judge(invoke, scene, size, negative, reuse=False):
    from reference.art.trials import trial
    key, payload, source = trial(scene, size)
    print(json.dumps(dict(attempt=1, scene=scene, size=size, reuse=reuse)), flush=True)
    carrier, send_ms = invoke('sender', request(key, source, payload, 3 if reuse else 0))
    parts = carrier.decode().split('\n\n## ')
    if len(parts) != 8 or '\n\n## '.join(p.partition('\n\n')[0] for p in parts).encode() != source:
        raise ValueError('Opening changed')
    print(json.dumps(dict(generated=1, send_ms=send_ms, carrier_bytes=len(carrier))), flush=True)
    output, read_ms = invoke('reader', request(key, carrier))
    if output != payload:
        raise ValueError('Fresh public receipt mismatch')
    print(json.dumps(dict(delivered=1, read_ms=read_ms, within_screen=max(send_ms, read_ms) <= 100_000)),
          flush=True)
    if negative:
        for mode, code in [(1, 4), (2, 3)]:
            invoke('sender', request(key, source, payload, mode), code)
        for index, (bad_key, damaged) in enumerate(mutations(key, carrier), 1):
            invoke('reader', request(bad_key, damaged), 2)
            print(json.dumps(dict(rejected_case=index)), flush=True)
        print(json.dumps(dict(rejected=4, cancelled=1, limited=1)), flush=True)


def mutations(key, carrier):
    yield secrets.token_bytes(16), carrier
    yield key, carrier.replace(b'## ', b'## ' + '新'.encode(), 1)
    at = carrier.index(b'\n\n') + 2
    yield key, carrier[:at] + '改'.encode() + carrier[at:]
    yield key, carrier + '。'.encode()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('model', 'probe', 'build', 'apk'):
        parser.add_argument('--' + name, type=Path, required=name != 'apk')
    parser.add_argument('--sender')
    parser.add_argument('--reader')
    parser.add_argument('--scene', type=int, choices=range(12), default=0)
    parser.add_argument('--size', type=int, choices=range(1, 157), default=25, metavar='BYTES')
    parser.add_argument('--reuse', action='store_true', help='Reuse current public prediction rows for sender self-check only')
    parser.add_argument('--workspace', action='store_true', help='Enforce the IME operation gate in the public processes')
    parser.add_argument('--negative', action='store_true')
    run(parser.parse_args())

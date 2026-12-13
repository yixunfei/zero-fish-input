"""Run a fixed public compact vector on one or two dedicated offline Android devices."""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import tempfile
from time import monotonic_ns

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from reference.replay import check_android, digest, PROBE_TIMEOUT_SECONDS, stage_android
from reference.art.prepare import verify_layout
import context_trace as trace

COUNTS = {'drawing': (410, 0), 'botanical': (457, 4)}


def public_sample(path, profile):
    if profile not in COUNTS:
        raise ValueError('Select a fixed public profile')
    with path.open('rb') as stream:
        raw = stream.read(16385)
    trace.public_sections(raw, drawing=profile == 'drawing', botanical=profile == 'botanical')
    return raw


def validate(profile, result):
    _, _, _, fingerprint, envelope = trace.vector(profile == 'drawing', profile == 'botanical')
    count, stops = COUNTS[profile]
    expected = f'Verified {fingerprint} {count} {stops} {envelope} {trace.PAYLOAD}'.encode('ascii')
    # Windows adb can translate the one terminal LF even for a non-PTY remote shell.
    if result.returncode or result.stdout not in (expected + b'\n', expected + b'\r\n'):
        raise ValueError('On-device public verification failed')
    return dict(profile=profile, rows=count, stops=stops, trace=fingerprint,
                envelope=envelope, payload=trace.PAYLOAD)


def check_role(dex, sender):
    with dex.open('rb') as stream:
        data = stream.read(1024 * 1024 + 1)
    verify_layout(data, (), sender)


def generate(serial, probe, model, sender_dex, apk, profile):
    if profile not in COUNTS:
        raise ValueError('Select a fixed public profile')
    check_role(sender_dex, True)
    with stage_android(serial, probe, model, art=(sender_dex, apk, None)) as (abi, adb, directory):
        command = f'cd {directory} && dalvikvm -Xmx512m -cp classes.dex:app.apk PublicSender {profile}'
        result = subprocess.run(adb + ['shell', '-T', command], stdin=subprocess.DEVNULL,
                                capture_output=True, timeout=PROBE_TIMEOUT_SECONDS)
        if result.returncode or len(result.stdout) > 32770:
            raise ValueError('On-device public generation failed')
        line = result.stdout
        raw = bytes.fromhex(line.decode('ascii'))
        encoded = raw.hex().encode('ascii')
        if line not in (encoded + b'\n', encoded + b'\r\n'):
            raise ValueError('Unexpected public generation output')
        trace.public_sections(raw, drawing=profile == 'drawing', botanical=profile == 'botanical')
        return abi, raw


def replay(serial, probe, model, dex, apk, carrier, profile, sender_dex=None, *,
           sender_serial=None, sender_probe=None):
    started = monotonic_ns()
    sender = {}
    paired = sender_serial is not None or sender_probe is not None
    if paired and (not sender_serial or sender_probe is None or sender_serial == serial
                   or sender_dex is None or carrier is not None or profile not in COUNTS):
        raise ValueError('Use a distinct sender device, its probe and the public sender DEX')
    if sender_dex is None:
        raw = public_sample(carrier, profile)
        check_role(dex, False)
    else:
        if carrier is not None:
            raise ValueError('Use separate sender and receiver DEX files without a carrier argument')
        check_role(dex, False)
        if paired:
            # Check the receiver before a potentially long send. Staging checks it again.
            expected_abi, _, _ = check_android(serial, probe, model)
        else:
            sender_serial, sender_probe = serial, probe
        sender_abi, raw = generate(sender_serial, sender_probe, model, sender_dex, apk, profile)
        if not paired:
            expected_abi = sender_abi
        sender = dict(sender_ms=(monotonic_ns()-started)//1_000_000, sender_dex_sha256=digest(sender_dex),
                      sender_abi=sender_abi, sender_probe_sha256=digest(sender_probe),
                      separate_devices=paired, carrier_bytes=len(raw))
        print(f'Generated {len(raw)} verified public bytes on {sender_abi}', file=sys.stderr, flush=True)
    with tempfile.TemporaryDirectory() as tmp:
        # Copy only checked bytes, even if the caller replaces the source during staging.
        sample = Path(tmp) / 'carrier.txt'
        sample.write_bytes(raw)
        with stage_android(serial, probe, model, art=(dex, apk, sample)) as (abi, adb, directory):
            if sender and expected_abi != abi:
                raise ValueError('The receiver ABI changed')
            command = f'cd {directory} && dalvikvm -Xmx512m -cp classes.dex:app.apk PublicReceiver {profile}'
            result = subprocess.run(adb + ['shell', '-T', command], stdin=subprocess.DEVNULL,
                                    capture_output=True, timeout=PROBE_TIMEOUT_SECONDS)
            report = validate(profile, result)
    return dict(abi=abi, probe_sha256=digest(probe), dex_sha256=digest(dex), apk_sha256=digest(apk),
                elapsed_ms=(monotonic_ns() - started) // 1_000_000, **sender, **report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True, help='Receiver or single test device')
    parser.add_argument('--sender-serial', help='Optional second device for public generation')
    parser.add_argument('--sender-probe', type=Path, help='Reference executable built for the second device')
    parser.add_argument('--profile', choices=COUNTS, required=True)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument('--carrier', type=Path)
    source.add_argument('--sender-dex', type=Path)
    for name in ('probe', 'model', 'dex', 'apk'):
        parser.add_argument('--' + name, type=Path, required=True)
    print(json.dumps(replay(**vars(parser.parse_args()))))

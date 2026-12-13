"""Run the two fixed public compact vectors on an offline Android test device."""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import tempfile
from time import monotonic_ns

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from reference.replay import digest, PROBE_TIMEOUT_SECONDS, stage_android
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


def replay(serial, probe, model, dex, apk, carrier, profile):
    raw = public_sample(carrier, profile)
    started = monotonic_ns()
    with tempfile.TemporaryDirectory() as tmp:
        # Copy only checked bytes, even if the caller replaces the source during staging.
        sample = Path(tmp) / 'carrier.txt'
        sample.write_bytes(raw)
        with stage_android(serial, probe, model, art=(dex, apk, sample)) as (abi, adb, directory):
            command = f'cd {directory} && dalvikvm -Xmx512m -cp classes.dex:app.apk PublicReceiver {profile}'
            result = subprocess.run(adb + ['shell', '-T', command], stdin=subprocess.DEVNULL,
                                    capture_output=True, timeout=PROBE_TIMEOUT_SECONDS)
            report = validate(profile, result)
    return dict(abi=abi, probe_sha256=digest(probe), dex_sha256=digest(dex), apk_sha256=digest(apk),
                elapsed_ms=(monotonic_ns() - started) // 1_000_000, **report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--profile', choices=COUNTS, required=True)
    for name in ('probe', 'model', 'dex', 'apk', 'carrier'):
        parser.add_argument('--' + name, type=Path, required=True)
    print(json.dumps(replay(**vars(parser.parse_args()))))

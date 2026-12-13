"""Public compact length boundaries on ART using only the synthetic predictor."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from reference import check_compact as compact
from reference import replay
from reference.art import prepare


def hash_hex(data):
    return sha256(data).hexdigest()


def check_dex(dex, cases):
    prepare.verify_layout(dex, (), False, synthetic=True)
    for length, salt, wire, raw in cases:
        message = (compact.SAMPLE * 7)[:length]
        if hash_hex(raw).encode() not in dex or raw.count(b'14:20') != 1:
            raise ValueError('Missing public carrier or time')
        for value in (salt, wire, sha256(wire).digest(), sha256(message).digest()):
            if value in dex or value.hex().encode() in dex.lower():
                raise ValueError('Unexpected answer bytes in the synthetic reader')
        for section in raw.split(b'\n\n## '):
            opening, reply = section.split(b'\n\n', 1)
            if opening in dex or reply in dex:
                raise ValueError('Unexpected sender text in the synthetic reader')


def validate(result, length, wire):
    payload = hash_hex((compact.SAMPLE * 7)[:length])
    expected = f'Verified {hash_hex(wire)} {payload}'.encode()
    if result.returncode or result.stdout not in (expected + b'\n', expected + b'\r\n'):
        raise ValueError('Unexpected Android boundary receipt')
    return dict(length=length, envelope_bytes=len(wire), envelope=hash_hex(wire), payload=payload)


def run(args):
    cases = list(compact.frozen_boundaries(
        lambda salt: replay.oracle(args.sender_classpath, 'derive', salt, drawing=True)))
    hashes = {hash_hex(case.carrier) for case in cases}
    if len(hashes) != 7:
        raise ValueError('Missing public boundary cases')
    prepare.prepare(args.output, args.gradle_home, args.sdk, boundary_hashes=hashes)
    dex = args.output / 'classes.dex'
    check_dex(dex.read_bytes(), cases)
    reports = []
    with replay.stage_synthetic(args.serial, dex, args.apk) as (abi, adb, folder):
        command = f'cd {folder} && dalvikvm -Xmx512m -cp classes.dex:app.apk PublicBoundaries'

        def receive(raw):
            return subprocess.run(adb + ['shell', '-T', command], input=raw, capture_output=True, timeout=180)

        for length, _, wire, raw in cases:
            reports.append(validate(receive(raw), length, wire))
            print(f'Checked {length} bytes in {len(wire)} on {abi}', file=sys.stderr, flush=True)
        raw = cases[-1].carrier
        for damaged in (b'', raw[:-1], raw + b'\n', raw.replace(b'14:20', b'14:21')):
            result = receive(damaged)
            if result.returncode != 1 or result.stdout:
                raise ValueError('Expected rejection with no output')
    return dict(abi=abi, dex=replay.digest(dex), apk=replay.digest(args.apk), receipts=reports)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--apk', type=Path, required=True)
    parser.add_argument('--sender-classpath', required=True)
    parser.add_argument('--gradle-home', type=Path, default=Path(os.environ.get('GRADLE_USER_HOME', Path.home()/'.gradle')))
    parser.add_argument('--sdk', type=Path, default=Path(os.environ.get('ANDROID_HOME', '.')))
    print(json.dumps(run(parser.parse_args())))

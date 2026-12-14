"""Interrupt an in-flight public CPU prediction, then reuse the released worker."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from reference.art.build_fresh import build, dependencies
from reference.replay import check_model, digest, stage_android


def verify(report):
    lines = report.splitlines()
    if len(lines) != 4 or lines[-1] != b'RESTARTED':
        raise ValueError('Missing or extra lifecycle result')
    times = {}
    for line in lines[:-1]:
        match = re.fullmatch(rb'(CANCELLED|TIMEOUT|LOW_MEMORY) ([0-9]{1,4})', line)
        if not match or match[1].decode() in times or int(match[2]) > 5000:
            raise ValueError('Invalid public stop result')
        times[match[1].decode()] = int(match[2])
    return times


def run(command):
    result = subprocess.run(command, capture_output=True, timeout=150)
    if result.returncode != 0:
        raise RuntimeError('Public lifecycle check failed')
    return verify(result.stdout)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('out', type=Path)
    parser.add_argument('--model', required=True, type=Path)
    parser.add_argument('--probe', required=True, type=Path)
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--serial')
    args = parser.parse_args()
    if bool(args.apk) != bool(args.serial):
        parser.error('Use --apk and --serial together')
    check_model(args.model)
    root = args.out.resolve()
    fingerprint = build(root, False, bool(args.serial), short=True, lifecycle=True)
    if args.serial:
        art = (root / 'classes.dex', args.apk, None)
        with stage_android(args.serial, args.probe, args.model, art=art) as (abi, adb, directory):
            command = f'cd {directory} && dalvikvm -Xmx512m -cp classes.dex:app.apk FreshLifecycle'
            times = run(adb + ['shell', '-T', command])
    else:
        abi = 'host'
        times = run(['java', '-Xmx512m', '-cp', str(root) + os.pathsep + dependencies(),
                     'FreshLifecycle', args.probe.resolve(), args.model.resolve()])
    print(json.dumps(dict(abi=abi, build=fingerprint, probe=digest(args.probe), stop_ms=times, restarted=True)))

"""Collect isolated public Rime deployment and installed footprint data on API 29."""

import argparse
import json
import re
from pathlib import Path
from zipfile import ZipFile

from emulator_p0 import APP, LATIN, require, sha
from first_chinese import verify_installed
from p2_input import P2Device, RUNNER, TEST, rows, write_json
from p2_input_trace import parse

SUITE = 'dev.zeroinput.ime.benchmark.PublicRimeDeploymentBenchmarkTest'
CASES = ('fresh', 'reuse', 'switch', 'failed_switch')


def installed_footprint(device):
    with_prefix = device.shell(f'pm path {APP}')
    apk = with_prefix.removeprefix('package:')
    require(re.fullmatch(r'/data/app/[\w./=+~\-]+/base\.apk', apk), 'Unexpected installed APK location')
    directory = apk.rsplit('/', 1)[0]
    sizes = [int(result.split()[0]) * 1024 for result in (
        device.shell(f'du -sk {apk}'), device.shell(f'du -sk {directory}'),
        device.shell(f'du -sk {directory}/lib'),
    )]
    return dict(zip(('apk_allocated_bytes', 'code_directory_allocated_bytes', 'native_allocated_bytes'), sizes, strict=True))


def locked_volumes(apk):
    with ZipFile(apk) as package:
        tables = json.loads(package.read('assets/rime/dictionary-archives.json'))['files']
        compiled = json.loads(package.read('assets/rime/prebuilt/manifest.json'))['files']
        source_hash_bytes = sum(item['bytes'] for item in tables.values()) + package.getinfo(
            'assets/rime/zeroinput_public.dict.yaml').file_size
    return {label: {'xz_input_bytes': sum(item['archiveBytes'] for item in entries),
                    'decoded_bytes': sum(item['bytes'] for item in entries)} for label, entries in (
        ('built_in_tables', tables.values()), ('prebuilt_artifacts', compiled.values()),
        ('tables_after_switch', [item for name, item in tables.items() if name != 'dicts/shici.dict.yaml']),
    )} | {'fresh_source_file_hash_bytes': source_hash_bytes}


def component(owner, method, signature):
    if owner.endswith('.RimeAssetInstaller'):
        if method == 'sha256' and signature.startswith('(Ljava/io/File;'):
            return 'file_sha256'
        if method in ('lastVerified', 'prebuiltMatches', 'prepareBase', 'installPrebuilt'):
            return method
    if owner.endswith('.XzDictionaryReader') and method == 'copy':
        return 'xz_decode'
    if owner.endswith('.RimeRuntime') and method == 'verifyDirectories':
        return 'native_verify'
    return None


def collect(args):
    device = P2Device(args)
    args.out.mkdir()
    hashes = {APP: sha(args.app), TEST: sha(args.fixture)}
    write_json(args.out / 'identity.json', {
        'avd': device.name, 'sha256': hashes, 'rounds': args.rounds, 'trace': args.trace,
        'locked_volumes': locked_volumes(args.app),
    })
    device.shell('ime set ' + LATIN)
    for package, apk in ((APP, args.app), (TEST, args.fixture)):
        require('Success' in device.adb('install', '-r', '-t', str(apk)), 'APK install failed')
        verify_installed(device, package, hashes[package])
    before = installed_footprint(device)
    result = device.shell(f'am instrument -w -r -e class {SUITE} -e publicDeploymentBenchmark true '
                          f'-e publicDeploymentRounds {args.rounds} '
                          f'-e publicDeploymentTrace {str(args.trace).lower()} {RUNNER}', timeout=1150)
    (args.out / 'platform.log').write_text(result + '\n', encoding='utf-8')
    require('OK (1 test)' in result and 'INSTRUMENTATION_CODE: -1' in result,
            f'Deployment fixture failed; see {args.out / "platform.log"}')
    cases = CASES[:2] if args.trace else CASES
    metrics = ['round', 'elapsed_ns', 'initial_allocated_bytes', 'final_allocated_bytes', 'total_peak_bytes',
               'staging_peak_bytes', 'disk_samples', 'rchar', 'physical_read_bytes', 'physical_write_bytes']
    record = {case: [dict(zip(metrics, row, strict=True)) for row in
                     rows(result, f'deploy_{case}', args.rounds, len(metrics))] for case in cases}
    write_json(args.out / 'samples.json', {'installed': before, 'deployment': record})
    if args.trace:
        name = 'p2-deployment-reuse.trace'
        data = device.binary('exec-out', 'run-as', APP, 'cat', f'files/{name}')
        (args.out / name).write_bytes(data)
        device.shell(f'run-as {APP} rm files/{name}')
        clocks = parse(data, component, 'zeroinput-engine-worker')
        write_json(args.out / 'reuse-method-samples.json', clocks)
        require(len(clocks['wall_us']['native_verify']) == 1 and 'prebuiltMatches' in clocks['wall_us'],
                'Missing reuse verification spans')
    device.ensure_offline()
    print(f'Collected {args.rounds} deployment round(s) in {args.out}', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--serial', required=True)
    parser.add_argument('--avd', required=True)
    parser.add_argument('--app', type=Path, required=True)
    parser.add_argument('--fixture', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--rounds', type=int, default=1)
    parser.add_argument('--trace', action='store_true')
    args = parser.parse_args()
    collect(args)


if __name__ == '__main__':
    main()

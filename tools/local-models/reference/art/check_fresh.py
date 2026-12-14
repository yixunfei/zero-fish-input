"""Check both JVM parsers and missing-model handling without starting any native code."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from reference.art.fresh import dependencies, execute, request
from reference.art.trials import trial
from reference.replay import stage_synthetic


def verify(build):
    cp = dependencies()
    with tempfile.TemporaryDirectory(dir=build) as tmp:
        # The synthetic predictor is confined to this subprocess. Parser checks use
        # the original build classpath and neither trial directory is modified.
        fixture = Path(__file__).resolve().parent / 'test' / 'WriterLimits.java'
        sender_cp = str(build / 'sender') + os.pathsep + cp
        subprocess.run(['javac', '--release', '17', '-proc:none', '-d', tmp, '-cp', sender_cp, fixture],
                       check=True, timeout=30)
        subprocess.run(['java', '-cp', tmp + os.pathsep + sender_cp, 'WriterLimits'], check=True, timeout=90)

        def check(role, data, status=2):
            command = ['java', '-cp', str(build / role) + os.pathsep + cp, 'Fresh' + role.title()]
            execute(command + ['unused', 'missing', '--workspace'], data, tmp, status)

        for group in ('drawing', 'brief', 'phrases'):
            for index in range(12):
                key, payload, source = trial(index, 25, group)
                # Exercise both parsers before spending the device budget on inference.
                check('sender', request(key, source, payload), 10)
                sections = source.split(b'\n\n')
                visible = b'\n\n'.join(s + '\n\n答。'.encode() for s in sections)
                check('reader', request(key, visible), 10)
        # A wrong-size model must take the same controlled exit as a missing one.
        (Path(tmp) / 'missing').write_bytes(b'GGUF')
        check('reader', request(key, visible), 10)
        for raw in (b'', key, key + b'\0\0', key + b'\x40\x01', request(key, visible)[:-1],
                    request(key, visible) + b'x', request(key, visible.replace(b'## ', b'x', 1)),
                    request(key, visible.replace(b'\n', b'\r\n')), request(key, visible + b'\0'),
                    request(key, visible + b'\xff'), request(key, visible + b'a' * 8192),
                    request(key, visible.replace(sections[1], sections[0])),
                    request(key, visible.replace(sections[1], sections[1] + b'<|')),
                    request(key, visible.replace(sections[1], sections[1] + b'\n'))):
            check('reader', raw)
        for size in (0, 157):
            check('sender', key + bytes([0, size]) + bytes(size) + request(key, source)[16:])
    print('Public capacity limits, request grammar and missing-model checks passed')


def verify_android(build, serial, apk):
    # Include control bytes in the credential and payload. The model is deliberately absent.
    # A truncated record must be rejected before attempting to open the weights.
    dex = build / 'sender/classes.dex'
    with stage_synthetic(serial, dex, apk) as (_, adb, directory):
        command = adb + ['shell', '-T', f'cd {directory} && dalvikvm -Xmx512m -cp classes.dex:app.apk FreshSender --workspace']
        _, _, source = trial(0, 1)
        for offset in (0, 128):
            values = bytes(range(offset, offset + 128))
            data = request(bytes([26]) * 16, source, values).hex().encode('ascii')
            execute(command, data, None, 10)
        for damaged in (data[:-1], data + b'0a', b'g' + data[1:], b'0' * 33121):
            execute(command, damaged, None, 2)
    print('Android control bytes and malformed input checks passed')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('build', type=Path)
    parser.add_argument('--serial')
    parser.add_argument('--apk', type=Path)
    args = parser.parse_args()
    if args.serial and args.apk:
        verify_android(args.build.resolve(), args.serial, args.apk)
    elif not args.serial and not args.apk:
        verify(args.build.resolve())
    else:
        parser.error('Use --serial and --apk together')

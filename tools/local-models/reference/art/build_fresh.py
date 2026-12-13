"""Compile the public reader before preparing any new trial input."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1]))
from reference.art.prepare import ROOT, classpath, rules, trace
import compact_answer_reference as compact


def check_reader(data):
    if not 0 < len(data) <= 1024 * 1024 or b'FreshReader' not in data or trace.DRAWING_PROFILE.encode() not in data:
        raise ValueError('Expected a bounded public reader with the selected profile')
    for marker in (trace.DRAWING_CARRIER, trace.BOTANICAL_CARRIER, trace.DRAWING_TRACE,
                   trace.BOTANICAL_TRACE, trace.PAYLOAD, trace.DRAWING_ENVELOPE, trace.BOTANICAL_ENVELOPE):
        if marker.encode() in data.lower() or bytes.fromhex(marker) in data:
            raise ValueError('Frozen sample in fresh reader')
    if any(key in data for key in (b'FreshSender', b'CompactWriter', b'public calibration passphrase',
                                   b'PublicIntervals', b'PublicReceiver', b'Inputs;')):
        raise ValueError('Unexpected test reader contents')


def dependencies():
    home = Path(os.environ.get('GRADLE_USER_HOME', Path.home()/'.gradle'))
    return classpath(home.resolve()) + os.pathsep + str(ROOT / 'ime-core/build/tmp/kotlin-classes/debug')


def build(output, sender, android):
    if compact.CONTEXT_PROFILE.hex() != trace.DRAWING_PROFILE:
        raise ValueError('Unexpected context profile')
    output.mkdir(parents=True, exist_ok=False)
    sources = ['PublicPredictor', 'CompactIntervals', 'FreshTrial']
    sources += ['CompactWriter', 'FreshSender'] if sender else ['FreshReader']
    with tempfile.TemporaryDirectory(dir=output) as tmp:
        config = Path(tmp) / 'Rules.java'
        config.write_text('\n'.join(rules(fresh=True)), encoding='utf-8')
        subprocess.run(['javac', '--release', '17', '-proc:none', '-encoding', 'UTF-8',
                        '-cp', dependencies(), '-d', tmp, ROOT / 'tools/themed-verse/CompactSevenReview.java',
                        config, *(HERE / (s + '.java') for s in sources)], check=True, timeout=60)
        files = sorted(Path(tmp).glob('*.class'))
        if android:
            sdk = Path(os.environ['ANDROID_HOME'])
            d8 = sdk / 'build-tools/36.0.0' / ('d8.bat' if os.name == 'nt' else 'd8')
            subprocess.run([d8, '--min-api', '26', '--lib', sdk / 'platforms/android-36/android.jar',
                            '--output', output, *files], check=True, timeout=120)
            data = (output / 'classes.dex').read_bytes()
        else:
            data = b''.join(f.read_bytes() for f in files)
            for f in files:
                f.rename(output / f.name)
        if not sender:
            check_reader(data)
        return hashlib.sha256(data).hexdigest()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--android', action='store_true')
    args = parser.parse_args()
    for role in ('reader', 'sender'):
        print(role, build(args.output.resolve() / role, role == 'sender', args.android), flush=True)

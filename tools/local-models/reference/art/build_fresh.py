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
from reference.art.prepare import ROOT, classpath, rules, short_profile, trace
import compact_answer_reference as compact


SHORT_PROFILE = '1007913659c526fda92d10fecfae2b222da7a2fd1173bf554f9843007f9b2d72'


def check_profile(data, short):
    selected, other = (SHORT_PROFILE, trace.DRAWING_PROFILE) if short else (trace.DRAWING_PROFILE, SHORT_PROFILE)
    if selected.encode() not in data or other.encode() in data:
        raise ValueError('Public trial build does not match the selected profile')


def check_reader(data, short=False):
    check_profile(data, short)
    if not 0 < len(data) <= 1024 * 1024 or b'FreshReader' not in data:
        raise ValueError('Expected a bounded public reader with the selected profile')
    for marker in (trace.DRAWING_CARRIER, trace.BOTANICAL_CARRIER, trace.DRAWING_TRACE,
                   trace.BOTANICAL_TRACE, trace.PAYLOAD, trace.DRAWING_ENVELOPE, trace.BOTANICAL_ENVELOPE):
        if marker.encode() in data.lower() or bytes.fromhex(marker) in data:
            raise ValueError('Frozen sample in fresh reader')
    if any(key in data for key in (b'FreshSender', b'CompactWriter', b'public calibration passphrase',
                                   b'PublicIntervals', b'PublicReceiver', b'Inputs;', b'FreshLifecycle')):
        raise ValueError('Unexpected test reader contents')


def dependencies():
    home = Path(os.environ.get('GRADLE_USER_HOME', Path.home()/'.gradle'))
    return os.pathsep.join([classpath(home.resolve()),
                            str(ROOT / 'ime-core/build/tmp/kotlin-classes/debug'),
                            str(ROOT / 'app/build/tmp/kotlin-classes/debug'),
                            str(ROOT / 'ai-api/build/classes/kotlin/main')])


def build(output, sender, android, short=False, *, lifecycle=False):
    if lifecycle and (sender or not short):
        raise ValueError('The isolated lifecycle check requires the short profile')
    if compact.CONTEXT_PROFILE.hex() != trace.DRAWING_PROFILE or (short and short_profile() != SHORT_PROFILE):
        raise ValueError('Unexpected context profile')
    output.mkdir(parents=True, exist_ok=False)
    sources = ['PublicPredictor', 'CompactIntervals', 'FreshTrial']
    if lifecycle:
        sources.append('FreshLifecycle')
    else:
        sources += ['CompactWriter', 'FreshSender'] if sender else ['FreshReader']
    with tempfile.TemporaryDirectory(dir=output) as tmp:
        config = Path(tmp) / 'Rules.java'
        config.write_text('\n'.join(rules(fresh=True, short=short)), encoding='utf-8')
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
        if lifecycle:
            if b'FreshLifecycle' not in data or b'FreshSender' in data or b'FreshReader' in data:
                raise ValueError('Unexpected lifecycle test contents')
            check_profile(data, short)
        elif sender:
            check_profile(data, short)
        else:
            check_reader(data, short)
        return hashlib.sha256(data).hexdigest()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--short', action='store_true')
    parser.add_argument('--android', action='store_true')
    args = parser.parse_args()
    for role in ('reader', 'sender'):
        print(role, build(args.output.resolve() / role, role == 'sender', args.android, args.short), flush=True)

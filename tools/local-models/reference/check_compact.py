"""Cross-check the public compact fixture using the two existing offline implementations."""

import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from prepare_host import HERE, ROOT, classpath
import brief_drawing_reference as brief
import compact_answer_reference as compact
import context_question_reference as context
from context_trace import RecordedPath, verify as verify_trace
from rolling_capacity import Capacity
from test_locked_answer_reference import PublicRows, Replay, SOURCES, REPLIES


PHRASE = b'public calibration passphrase v1'
SAMPLE = b'public sectioned password'


def verify_recorded_context(derive, authenticate, open_rust, *, botanical=False):
    """Check the same public trace as the device runner, then independently rebuild its text."""
    name = 'compact-botanical-v1.json' if botanical else 'compact-mandarin-context-v1.json'
    profile = brief.PROFILE if botanical else compact.CONTEXT_PROFILE
    records = json.loads((HERE.parent / 'fixtures' / name).read_bytes())
    text = '\n\n'.join(item['text'] for item in records)
    openings = tuple(context.receiver_cues(text))
    recovered = {}

    def check(data):
        binding, wire = data[:32], data[32:]
        digest = authenticate(binding, wire)
        if digest != sha256(SAMPLE).digest() or open_rust(binding, wire) != SAMPLE:
            raise ValueError('Public payload mismatch')
        recovered.update(binding=binding, wire=wire)
        return digest

    def root(salt):
        recovered['salt'] = salt
        return derive(salt)

    verify_trace(records, root, check, drawing=not botanical, botanical=botanical)

    def seal(binding):
        if binding != recovered['binding']:
            raise ValueError('Changed public source binding')
        return recovered['wire']

    capacity = Capacity(compact.partition(len(recovered['wire']), compact.PARTS))
    rebuilt = compact._encode(openings, RecordedPath(records), profile, recovered['salt'], derive, seal,
                              observe=capacity.observe)
    if rebuilt != text:
        raise ValueError('Noncanonical public compact carrier')
    result = capacity.report()
    if result['completed_bits'] != result['required_bits']:
        raise ValueError('Incomplete public block accounting')
    print('Public botanical capacity:' if botanical else 'Public drawing capacity:', json.dumps(result), flush=True)
    print(f'Authenticated {name} in Rust and JVM and rebuilt the exact carrier', flush=True)


def verify(cp, rust):
    def java(data, *args):
        return subprocess.run(['java', '-cp', cp, 'PublicCompact', *args], input=data, check=True,
                              stdout=subprocess.PIPE, timeout=60).stdout

    def pipe(operation, binding, data):
        return subprocess.run([rust, operation, 'passphrase'], input=PHRASE + binding + data, check=True,
                              stdout=subprocess.PIPE, timeout=30).stdout

    def require(condition):
        if not condition:
            raise ValueError('Public compact fixture mismatch')

    fixture = json.loads((HERE.parent / 'fixtures/compact-public-answers-v1.json').read_bytes())
    require(fixture['profile'] == compact.PROFILE.hex() and fixture['length'] == len(SAMPLE))
    binding = bytes.fromhex(fixture['binding'])

    def seal(context):
        require(context == binding)
        return bytes.fromhex(fixture['wire'])

    def derive(salt):
        return java(salt, 'derive')

    def authenticate(context, wire):
        return java(context + wire, 'check', str(len(SAMPLE)))

    text = compact.encode_fixture(SOURCES, REPLIES, PublicRows(), bytes.fromhex(fixture['salt']), derive, seal)
    require(sha256(text.encode()).hexdigest() == fixture['carrier_sha256'])
    require(compact.decode_fixture(text, Replay(), derive, authenticate) == sha256(SAMPLE).digest())
    print('Recovered the frozen public sample using synthetic rows', flush=True)
    for botanical in (False, True):
        verify_recorded_context(derive, authenticate, lambda source, wire: pipe('open', source, wire),
                                botanical=botanical)
    for length in (1, 25, 28, 29, 92, 93, 156):
        message = (SAMPLE * 7)[:length]
        rust_wire = pipe('seal', binding, message)
        jvm_wire = java(binding, 'seal', str(length))
        require(len(rust_wire) == len(jvm_wire) == compact.envelope_size(length))
        compact.validate_wire(rust_wire)
        compact.validate_wire(jvm_wire)
        require(java(binding + rust_wire, 'check', str(length)) == sha256(message).digest())
        require(pipe('open', binding, jvm_wire) == message)
        print(f'Passed both directions and JVM rejection checks for {length} public bytes', flush=True)
    try:
        compact.validate_wire(pipe('seal', binding, (SAMPLE * 7)[:157]))
    except ValueError:
        return
    raise ValueError('Accepted an oversize public envelope')


def run(args):
    with TemporaryDirectory() as output:
        cp = os.pathsep.join((output, classpath(args.gradle_home.resolve()),
                              str(ROOT / 'ime-core/build/tmp/kotlin-classes/debug')))
        subprocess.run(['javac', '-proc:none', '-encoding', 'UTF-8', '-cp', cp, '-d', output,
                        ROOT / 'tools/themed-verse/CompactSevenReview.java', HERE / 'PublicCompact.java'],
                       check=True, timeout=60)
        verify(cp, args.rust.resolve(strict=True))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('rust', type=Path)
    parser.add_argument('--gradle-home', type=Path, default=Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')))
    run(parser.parse_args())
